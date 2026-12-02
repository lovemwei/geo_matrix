package cn.itence.geo.common.idempotency;

import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Component;

/**
 * 幂等记录存取。写入与接管使用行级条件更新，并发同键只允许一个执行方。
 */
@Component
public class IdempotencyStore {

    private final JdbcTemplate jdbc;

    public IdempotencyStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record ExistingRecord(long id, String requestHash, String status, Integer responseStatus,
                                 String responseBody, String responseContentType, Instant expiresAt) {
        public boolean completed() {
            return "COMPLETED".equals(status);
        }
    }

    /**
     * 写入 IN_PROGRESS 记录并返回行 ID。同键记录已存在时抛 DuplicateKeyException。
     */
    public long begin(String tenantId, String operatorId, String idemKey, String scope,
                      String scopeHash, String requestHash, Instant expiresAt) {
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement(
                    "INSERT INTO idempotency_record "
                            + "(tenant_id, operator_id, idem_key, scope, scope_hash, request_hash, status, created_at, expires_at) "
                            + "VALUES (?, ?, ?, ?, ?, ?, 'IN_PROGRESS', ?, ?)",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, tenantId);
            ps.setString(2, operatorId);
            ps.setString(3, idemKey);
            ps.setString(4, scope);
            ps.setString(5, scopeHash);
            ps.setString(6, requestHash);
            ps.setTimestamp(7, Timestamp.from(Instant.now()));
            ps.setTimestamp(8, Timestamp.from(expiresAt));
            return ps;
        }, keys);
        Number key = keys.getKey();
        if (key == null) {
            throw new IllegalStateException("幂等记录未返回主键");
        }
        return key.longValue();
    }

    public Optional<ExistingRecord> find(String tenantId, String operatorId, String scopeHash, String idemKey) {
        List<ExistingRecord> rows = jdbc.query(
                "SELECT id, request_hash, status, response_status, response_body, response_content_type, expires_at "
                        + "FROM idempotency_record "
                        + "WHERE tenant_id = ? AND operator_id = ? AND scope_hash = ? AND idem_key = ?",
                (rs, rowNum) -> new ExistingRecord(
                        rs.getLong(1),
                        rs.getString(2),
                        rs.getString(3),
                        rs.getObject(4, Integer.class),
                        rs.getString(5),
                        rs.getString(6),
                        rs.getTimestamp(7).toInstant()),
                tenantId, operatorId, scopeHash, idemKey);
        return rows.stream().findFirst();
    }

    /**
     * 接管超时的 IN_PROGRESS 记录。返回 false 表示已被并发请求接管或已完成。
     */
    public boolean tryTakeoverExpired(long id, Instant newExpiresAt) {
        int updated = jdbc.update(
                "UPDATE idempotency_record SET expires_at = ? "
                        + "WHERE id = ? AND status = 'IN_PROGRESS' AND expires_at <= ?",
                Timestamp.from(newExpiresAt), id, Timestamp.from(Instant.now()));
        return updated > 0;
    }

    /**
     * 落库处理结果。仅 IN_PROGRESS 状态可完成；接管竞态下后完成方写入被守卫拒绝，响应仍正常返回客户端。
     */
    public void complete(long id, int responseStatus, String responseBody, String contentType) {
        jdbc.update(
                "UPDATE idempotency_record SET status = 'COMPLETED', response_status = ?, "
                        + "response_body = ?, response_content_type = ?, completed_at = ? "
                        + "WHERE id = ? AND status = 'IN_PROGRESS'",
                responseStatus, responseBody, contentType, Timestamp.from(Instant.now()), id);
    }
}
