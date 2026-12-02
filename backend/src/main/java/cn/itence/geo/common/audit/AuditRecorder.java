package cn.itence.geo.common.audit;

import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * 关键操作审计留痕：发布、对账、授权、设备与算粒变化等。
 * 独立于业务事务执行，业务失败不应连带丢失审计记录。
 */
@Component
public class AuditRecorder {

    private static final Logger log = LoggerFactory.getLogger(AuditRecorder.class);

    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;

    public AuditRecorder(JdbcTemplate jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    public record AuditEntry(String tenantId, String operatorId, String action,
                             String entityType, String entityId, String requestId,
                             Map<String, Object> detail) {

        public static AuditEntry of(String tenantId, String operatorId, String action) {
            return new AuditEntry(tenantId, operatorId, action, null, null, null, null);
        }
    }

    public void record(AuditEntry entry) {
        String detailJson = serializeDetail(entry.detail());
        try {
            jdbc.update(con -> {
                PreparedStatement ps = con.prepareStatement(
                        "INSERT INTO audit_log (id, occurred_at, tenant_id, operator_id, action, "
                                + "entity_type, entity_id, request_id, detail) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)");
                ps.setString(1, UUID.randomUUID().toString());
                ps.setTimestamp(2, Timestamp.from(Instant.now()));
                ps.setString(3, entry.tenantId());
                ps.setString(4, entry.operatorId());
                ps.setString(5, entry.action());
                ps.setString(6, entry.entityType());
                ps.setString(7, entry.entityId());
                ps.setString(8, entry.requestId());
                ps.setString(9, detailJson);
                return ps;
            });
        } catch (RuntimeException ex) {
            // 审计失败不阻断业务流程，但必须留日志供追查
            log.error("审计写入失败 action={} entity={}/{} detailJson={}",
                    entry.action(), entry.entityType(), entry.entityId(), detailJson, ex);
        }
    }

    private String serializeDetail(Map<String, Object> detail) {
        if (detail == null || detail.isEmpty()) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(detail);
        } catch (Exception ex) {
            // 可展示字段序列化失败时降级为键列表，避免审计整体丢失
            log.warn("审计 detail 序列化失败，降级为键列表 keys={}", detail.keySet(), ex);
            return "{\"detailKeys\": " + objectMapper.valueToTree(detail.keySet()).toString() + "}";
        }
    }
}
