package cn.itence.geo.creation;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** 创作请求与子任务存取；子任务用 FOR UPDATE SKIP LOCKED 认领，避免多 Worker 抢同一项。 */
@Component
public class CreationRepository {

    private static final String PROMPT_COLUMNS = "prompt_title_id, prompt_title_version, prompt_topic_id, "
            + "prompt_topic_version, prompt_description_id, prompt_description_version, prompt_image_id, "
            + "prompt_image_version, prompt_context_id, prompt_context_version";

    private final JdbcTemplate jdbc;

    public CreationRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void insertRequest(CreationRequest request) {
        List<Object> values = new ArrayList<>(Arrays.asList(
                request.id(), request.tenantId(), request.projectId(), request.knowledgeBaseId(),
                request.knowledgeVersion(), request.businessWords(), request.regionMode(), request.city(),
                request.brandName(), request.titleCount(), request.topicCount(), request.descriptionCount(),
                request.imageCount(), request.descriptionLength(), request.imageSpec(), request.status(),
                request.estimatedGrain(), request.reservedGrain(), request.settledGrain(), request.createdBy(),
                Timestamp.from(request.createdAt()), Timestamp.from(request.updatedAt())));
        for (String type : CreationRequest.PROMPT_TYPES) {
            var prompt = request.promptVersions().get(type);
            values.add(prompt == null ? null : prompt.templateId());
            values.add(prompt == null ? null : prompt.version());
        }
        jdbc.update("INSERT INTO creation_request (id, tenant_id, project_id, knowledge_base_id, knowledge_version, "
                        + "business_words, region_mode, city, brand_name, title_count, topic_count, description_count, "
                        + "image_count, description_length, image_spec, status, estimated_grain, reserved_grain, "
                        + "settled_grain, created_by, created_at, updated_at, " + PROMPT_COLUMNS + ") "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, "
                        + "?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", values.toArray());
    }

    public void insertJob(CreationJob job) {
        jdbc.update("INSERT INTO creation_job (id, request_id, tenant_id, project_id, type, requested_count, "
                        + "succeeded_count, status, estimated_grain, settled_grain, attempts, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                job.id(), job.requestId(), job.tenantId(), job.projectId(), job.type(), job.requestedCount(),
                job.succeededCount(), job.status(), job.estimatedGrain(), job.settledGrain(), job.attempts(),
                Timestamp.from(job.createdAt()), Timestamp.from(job.updatedAt()));
    }

    public Optional<CreationRequest> findRequest(String requestId) {
        List<CreationRequest> rows = jdbc.query(requestSql() + " WHERE id = ?", requestMapper(), requestId);
        return rows.stream().findFirst();
    }

    public List<CreationRequest> listRequests(String tenantId, String projectId, String status) {
        StringBuilder sql = new StringBuilder(requestSql()).append(" WHERE tenant_id = ? AND project_id = ?");
        List<Object> args = new ArrayList<>(List.of(tenantId, projectId));
        if (status != null) {
            sql.append(" AND status = ?");
            args.add(status);
        }
        sql.append(" ORDER BY created_at DESC LIMIT 100");
        return jdbc.query(sql.toString(), requestMapper(), args.toArray());
    }

    public List<CreationJob> listJobs(String requestId) {
        return jdbc.query(jobSql() + " WHERE request_id = ? ORDER BY created_at", jobMapper(), requestId);
    }

    public Optional<CreationJob> findJob(String jobId) {
        List<CreationJob> rows = jdbc.query(jobSql() + " WHERE id = ?", jobMapper(), jobId);
        return rows.stream().findFirst();
    }

    public Optional<CreationJob> lockJob(String jobId) {
        return jdbc.query(jobSql() + " WHERE id = ? FOR UPDATE", jobMapper(), jobId).stream().findFirst();
    }

    /** 认领一个待处理子任务：锁定行、置 RUNNING、尝试次数加一。 */
    @Transactional
    public Optional<CreationJob> claimNextJob() {
        List<String> ids = jdbc.query(
                "SELECT id FROM creation_job WHERE status = 'PENDING' ORDER BY created_at LIMIT 1 "
                        + "FOR UPDATE SKIP LOCKED",
                (rs, rowNum) -> rs.getString(1));
        if (ids.isEmpty()) {
            return Optional.empty();
        }
        String jobId = ids.get(0);
        jdbc.update("UPDATE creation_job SET status = 'RUNNING', attempts = attempts + 1, updated_at = ? "
                + "WHERE id = ?", Timestamp.from(Instant.now()), jobId);
        return findJob(jobId);
    }

    public void completeJob(String jobId, int succeededCount, String status, long settledGrain, String error) {
        jdbc.update("UPDATE creation_job SET status = ?, succeeded_count = ?, settled_grain = ?, last_error = ?, "
                + "updated_at = ? WHERE id = ?",
                status, succeededCount, settledGrain, error, Timestamp.from(Instant.now()), jobId);
    }

    public void requeueJob(String jobId) {
        jdbc.update("UPDATE creation_job SET status = 'PENDING', last_error = NULL, updated_at = ? WHERE id = ?",
                Timestamp.from(Instant.now()), jobId);
    }

    public void updateRequest(String requestId, String status, long settledGrain) {
        jdbc.update("UPDATE creation_request SET status = ?, settled_grain = ?, updated_at = ? WHERE id = ?",
                status, settledGrain, Timestamp.from(Instant.now()), requestId);
    }

    public long sumSettled(String requestId) {
        Long value = jdbc.queryForObject("SELECT COALESCE(SUM(settled_grain), 0) FROM creation_job WHERE request_id = ?",
                Long.class, requestId);
        return value == null ? 0 : value;
    }

    /** 监控：租户内创作子任务总量。 */
    public Long jobTotal(String tenantId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM creation_job WHERE tenant_id = ?", Long.class, tenantId);
    }

    /** 监控：按状态统计创作子任务。 */
    public Long jobCountByStatus(String tenantId, String status) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM creation_job WHERE tenant_id = ? AND status = ?",
                Long.class, tenantId, status);
    }

    public List<String> jobStatuses(String requestId) {
        return jdbc.query("SELECT status FROM creation_job WHERE request_id = ?",
                (rs, rowNum) -> rs.getString(1), requestId);
    }

    public String knowledgeSnapshot(String baseId, int versionNo) {
        List<String> rows = jdbc.query("SELECT snapshot FROM knowledge_version WHERE base_id = ? AND version_no = ?",
                (rs, rowNum) -> rs.getString(1), baseId, versionNo);
        return rows.stream().findFirst().orElse(null);
    }

    private String requestSql() {
        return "SELECT id, tenant_id, project_id, knowledge_base_id, knowledge_version, business_words, region_mode, "
                + "city, brand_name, title_count, topic_count, description_count, image_count, description_length, "
                + "image_spec, status, estimated_grain, reserved_grain, settled_grain, created_by, created_at, "
                + "updated_at, " + PROMPT_COLUMNS + " FROM creation_request";
    }

    private String jobSql() {
        return "SELECT id, request_id, tenant_id, project_id, type, requested_count, succeeded_count, status, "
                + "estimated_grain, settled_grain, attempts, last_error, created_at, updated_at FROM creation_job";
    }

    private RowMapper<CreationRequest> requestMapper() {
        return (rs, rowNum) -> new CreationRequest(rs.getString(1), rs.getString(2), rs.getString(3),
                rs.getString(4), rs.getInt(5), rs.getString(6), rs.getString(7), rs.getString(8), rs.getString(9),
                rs.getInt(10), rs.getInt(11), rs.getInt(12), rs.getInt(13), rs.getInt(14), rs.getString(15),
                rs.getString(16), rs.getLong(17), rs.getLong(18), rs.getLong(19), rs.getString(20),
                rs.getTimestamp(21).toInstant(), rs.getTimestamp(22).toInstant(), promptVersions(rs));
    }

    private Map<String, CreationRequest.PromptRef> promptVersions(ResultSet rs) throws SQLException {
        Map<String, CreationRequest.PromptRef> versions = new LinkedHashMap<>();
        for (String type : CreationRequest.PROMPT_TYPES) {
            String prefix = "prompt_" + type.toLowerCase(Locale.ROOT);
            String id = rs.getString(prefix + "_id");
            Integer version = rs.getObject(prefix + "_version", Integer.class);
            if (id != null && version != null) {
                versions.put(type, new CreationRequest.PromptRef(id, version));
            }
        }
        return versions;
    }

    private RowMapper<CreationJob> jobMapper() {
        return (rs, rowNum) -> new CreationJob(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                rs.getString(5), rs.getInt(6), rs.getInt(7), rs.getString(8), rs.getLong(9), rs.getLong(10),
                rs.getInt(11), rs.getString(12), rs.getTimestamp(13).toInstant(), rs.getTimestamp(14).toInstant());
    }
}
