package cn.itence.geo.graphics;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import cn.itence.geo.common.error.BusinessException;
import cn.itence.geo.common.error.ErrorCode;

/**
 * 智能制图任务存取：单表既做业务记录又做队列，租约过期的执行中任务可被其他 Worker 收回。
 */
@Component
public class SmartImageTaskRepository {

    private static final TypeReference<List<String>> STRING_LIST = new TypeReference<>() {};

    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;
    private final long leaseSeconds;

    public SmartImageTaskRepository(JdbcTemplate jdbc, ObjectMapper objectMapper,
                                    @Value("${geo.smart-image.lease-seconds:180}") long leaseSeconds) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
        this.leaseSeconds = leaseSeconds;
    }

    public void insert(SmartImageTask task) {
        jdbc.update("INSERT INTO smart_image_task (id, tenant_id, project_id, title_category, titles_json, "
                        + "knowledge_base_id, template_id, article_length, image_count, group_id, status, "
                        + "succeeded_count, estimated_grain, reserved_grain, settled_grain, attempts, available_at, "
                        + "lease_until, last_error, created_by, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                task.id(), task.tenantId(), task.projectId(), task.titleCategory(), json(task.titles()),
                task.knowledgeBaseId(), task.templateId(), task.articleLength(), task.imageCount(), task.groupId(),
                task.status(), task.succeededCount(), task.estimatedGrain(), task.reservedGrain(),
                task.settledGrain(), task.attempts(), Timestamp.from(task.availableAt()),
                task.leaseUntil() == null ? null : Timestamp.from(task.leaseUntil()), task.lastError(),
                task.createdBy(), Timestamp.from(task.createdAt()), Timestamp.from(task.updatedAt()));
    }

    public Optional<SmartImageTask> find(String id) {
        return jdbc.query(sql() + " WHERE id = ?", mapper(), id).stream().findFirst();
    }

    public List<SmartImageTask> list(String tenantId, String projectId, int limit) {
        return jdbc.query(sql() + " WHERE tenant_id = ? AND project_id = ? ORDER BY created_at DESC LIMIT ?",
                mapper(), tenantId, projectId, limit);
    }

    /** 认领：待处理且到点，或租约已过期的执行中任务。 */
    @Transactional
    public Optional<SmartImageTask> claimNext() {
        Instant now = Instant.now();
        List<String> ids = jdbc.query(
                "SELECT id FROM smart_image_task "
                        + "WHERE (status = 'PENDING' AND available_at <= ?) "
                        + "OR (status = 'RUNNING' AND lease_until IS NOT NULL AND lease_until < ?) "
                        + "ORDER BY created_at LIMIT 1 FOR UPDATE SKIP LOCKED",
                (rs, rowNum) -> rs.getString(1), Timestamp.from(now), Timestamp.from(now));
        if (ids.isEmpty()) {
            return Optional.empty();
        }
        String id = ids.get(0);
        jdbc.update("UPDATE smart_image_task SET status = 'RUNNING', attempts = attempts + 1, lease_until = ?, "
                + "updated_at = ? WHERE id = ?", Timestamp.from(now.plusSeconds(leaseSeconds)),
                Timestamp.from(now), id);
        return find(id);
    }

    public void complete(String id, String status, int succeededCount, long settledGrain, String error) {
        jdbc.update("UPDATE smart_image_task SET status = ?, succeeded_count = ?, settled_grain = ?, "
                        + "last_error = ?, lease_until = NULL, updated_at = ? WHERE id = ?",
                status, succeededCount, settledGrain, truncate(error), Timestamp.from(Instant.now()), id);
    }

    /** 重新排队：保留已成功张数，清空错误与租约。 */
    public void requeue(String id) {
        Instant now = Instant.now();
        jdbc.update("UPDATE smart_image_task SET status = 'PENDING', available_at = ?, lease_until = NULL, "
                + "last_error = NULL, updated_at = ? WHERE id = ?",
                Timestamp.from(now), Timestamp.from(now), id);
    }

    private String sql() {
        return "SELECT id, tenant_id, project_id, title_category, titles_json, knowledge_base_id, template_id, "
                + "article_length, image_count, group_id, status, succeeded_count, estimated_grain, reserved_grain, "
                + "settled_grain, attempts, available_at, lease_until, last_error, created_by, created_at, "
                + "updated_at FROM smart_image_task";
    }

    private RowMapper<SmartImageTask> mapper() {
        return (rs, rowNum) -> new SmartImageTask(rs.getString(1), rs.getString(2), rs.getString(3),
                rs.getString(4), readList(rs.getString(5)), rs.getString(6), rs.getString(7), rs.getInt(8),
                rs.getInt(9), rs.getString(10), rs.getString(11), rs.getInt(12), rs.getLong(13),
                rs.getLong(14), rs.getLong(15), rs.getInt(16), rs.getTimestamp(17).toInstant(),
                rs.getTimestamp(18) == null ? null : rs.getTimestamp(18).toInstant(),
                rs.getString(19), rs.getString(20), rs.getTimestamp(21).toInstant(),
                rs.getTimestamp(22) == null ? null : rs.getTimestamp(22).toInstant());
    }

    private String json(List<String> titles) {
        try {
            return objectMapper.writeValueAsString(new ArrayList<>(titles));
        } catch (JsonProcessingException ex) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "标题列表序列化失败");
        }
    }

    private List<String> readList(String json) {
        try {
            return objectMapper.readValue(json, STRING_LIST);
        } catch (JsonProcessingException ex) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "标题列表解析失败");
        }
    }

    private String truncate(String message) {
        if (message == null) {
            return null;
        }
        return message.length() > 255 ? message.substring(0, 255) : message;
    }
}
