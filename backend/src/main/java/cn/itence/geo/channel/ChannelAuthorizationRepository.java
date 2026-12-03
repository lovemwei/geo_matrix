package cn.itence.geo.channel;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Component;

/** 渠道授权会话：一次性状态、时效校验与完成记录。 */
@Component
public class ChannelAuthorizationRepository {

    private static final String COLUMNS = "SELECT id, tenant_id, project_id, account_id, channel, state, status, "
            + "redirect_uri, created_by, created_at, expires_at, completed_at FROM channel_authorization";

    private final JdbcTemplate jdbc;

    public ChannelAuthorizationRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record Authorization(String id, String tenantId, String projectId, String accountId, String channel,
                                String state, String status, String redirectUri, String createdBy,
                                Instant createdAt, Instant expiresAt, Instant completedAt) {
    }

    public void insert(Authorization row) {
        jdbc.update("INSERT INTO channel_authorization (id, tenant_id, project_id, account_id, channel, state, "
                        + "status, redirect_uri, created_by, created_at, expires_at, completed_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                row.id(), row.tenantId(), row.projectId(), row.accountId(), row.channel(), row.state(),
                row.status(), row.redirectUri(), row.createdBy(), Timestamp.from(row.createdAt()),
                Timestamp.from(row.expiresAt()),
                row.completedAt() == null ? null : Timestamp.from(row.completedAt()));
    }

    /** 事务内行锁：同一授权会话的并发完成被串行化，只有一次能拿到 PENDING。 */
    public Optional<Authorization> findByIdForUpdate(String id) {
        return jdbc.query(COLUMNS + " WHERE id = ? FOR UPDATE", mapper(), id).stream().findFirst();
    }

    public int complete(String id, Instant completedAt) {
        return jdbc.update("UPDATE channel_authorization SET status = 'COMPLETED', completed_at = ? "
                + "WHERE id = ? AND status = 'PENDING'", Timestamp.from(completedAt), id);
    }

    public int expire(String id) {
        return jdbc.update("UPDATE channel_authorization SET status = 'EXPIRED' WHERE id = ? AND status = 'PENDING'",
                id);
    }

    /** 撤销账号时作废仍待完成的会话，避免旧会话把账号重新置为已授权。 */
    public int revokePendingByAccount(String accountId) {
        return jdbc.update("UPDATE channel_authorization SET status = 'REVOKED' "
                + "WHERE account_id = ? AND status = 'PENDING'", accountId);
    }

    private RowMapper<Authorization> mapper() {
        return (rs, rowNum) -> new Authorization(rs.getString(1), rs.getString(2), rs.getString(3),
                rs.getString(4), rs.getString(5), rs.getString(6), rs.getString(7), rs.getString(8),
                rs.getString(9), rs.getTimestamp(10).toInstant(), rs.getTimestamp(11).toInstant(),
                rs.getTimestamp(12) == null ? null : rs.getTimestamp(12).toInstant());
    }
}
