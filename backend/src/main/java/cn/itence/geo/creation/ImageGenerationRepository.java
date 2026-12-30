package cn.itence.geo.creation;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 图片生成请求与任务存取。任务用 FOR UPDATE SKIP LOCKED 认领，
 * 租约过期的 RUNNING 任务可被其他 Worker 收回，避免进程中断后长期卡住。
 */
@Component
public class ImageGenerationRepository {

    private final JdbcTemplate jdbc;
    private final long leaseSeconds;

    public ImageGenerationRepository(JdbcTemplate jdbc,
                                     @Value("${geo.image.lease-seconds:120}") long leaseSeconds) {
        this.jdbc = jdbc;
        this.leaseSeconds = leaseSeconds;
    }

    /** 产物引用：读素材表取已入库的张数，补跑时只补缺失序号。 */
    public record OutputRow(String assetId, String originalName, Integer width, Integer height, int outputNo,
                            Instant createdAt) {
    }

    public void insertGeneration(ImageGeneration generation) {
        jdbc.update("INSERT INTO image_generation (id, tenant_id, project_id, prompt, negative_prompt, spec, mode, "
                        + "image_count, group_id, reference_asset_ids, status, succeeded_count, estimated_grain, "
                        + "reserved_grain, settled_grain, created_by, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                generation.id(), generation.tenantId(), generation.projectId(), generation.prompt(),
                generation.negativePrompt(), generation.spec(), generation.mode(), generation.imageCount(),
                generation.groupId(), joinIds(generation.referenceAssetIds()), generation.status(),
                generation.succeededCount(), generation.estimatedGrain(), generation.reservedGrain(),
                generation.settledGrain(), generation.createdBy(), Timestamp.from(generation.createdAt()),
                Timestamp.from(generation.updatedAt()));
    }

    public void insertJob(ImageGenerationJob job) {
        jdbc.update("INSERT INTO image_generation_job (id, generation_id, tenant_id, project_id, requested_count, "
                        + "succeeded_count, status, attempts, available_at, lease_until, last_error, created_at, "
                        + "updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                job.id(), job.generationId(), job.tenantId(), job.projectId(), job.requestedCount(),
                job.succeededCount(), job.status(), job.attempts(), Timestamp.from(job.availableAt()),
                job.leaseUntil() == null ? null : Timestamp.from(job.leaseUntil()), job.lastError(),
                Timestamp.from(job.createdAt()), Timestamp.from(job.updatedAt()));
    }

    public Optional<ImageGeneration> findGeneration(String generationId) {
        return jdbc.query(generationSql() + " WHERE id = ?", generationMapper(), generationId)
                .stream().findFirst();
    }

    public List<ImageGeneration> listGenerations(String tenantId, String projectId, int limit) {
        return jdbc.query(generationSql() + " WHERE tenant_id = ? AND project_id = ? "
                        + "ORDER BY created_at DESC LIMIT ?",
                generationMapper(), tenantId, projectId, limit);
    }

    public Optional<ImageGenerationJob> findJob(String jobId) {
        return jdbc.query(jobSql() + " WHERE id = ?", jobMapper(), jobId).stream().findFirst();
    }

    public Optional<ImageGenerationJob> findJobByGeneration(String generationId) {
        return jdbc.query(jobSql() + " WHERE generation_id = ?", jobMapper(), generationId).stream().findFirst();
    }

    public Optional<ImageGenerationJob> lockJobByGeneration(String generationId) {
        return jdbc.query(jobSql() + " WHERE generation_id = ? FOR UPDATE", jobMapper(), generationId)
                .stream().findFirst();
    }

    /** 认领一个可执行任务：待处理且到点，或租约已过期的执行中任务。 */
    @Transactional
    public Optional<ImageGenerationJob> claimNextJob() {
        Instant now = Instant.now();
        List<String> ids = jdbc.query(
                "SELECT id FROM image_generation_job "
                        + "WHERE (status = 'PENDING' AND available_at <= ?) "
                        + "OR (status = 'RUNNING' AND lease_until IS NOT NULL AND lease_until < ?) "
                        + "ORDER BY created_at LIMIT 1 FOR UPDATE SKIP LOCKED",
                (rs, rowNum) -> rs.getString(1), Timestamp.from(now), Timestamp.from(now));
        if (ids.isEmpty()) {
            return Optional.empty();
        }
        String jobId = ids.get(0);
        jdbc.update("UPDATE image_generation_job SET status = 'RUNNING', attempts = attempts + 1, lease_until = ?, "
                + "updated_at = ? WHERE id = ?", Timestamp.from(now.plusSeconds(leaseSeconds)),
                Timestamp.from(now), jobId);
        return findJob(jobId);
    }

    public void completeJob(String jobId, int succeededCount, String status, String error) {
        jdbc.update("UPDATE image_generation_job SET status = ?, succeeded_count = ?, last_error = ?, "
                        + "lease_until = NULL, updated_at = ? WHERE id = ?",
                status, succeededCount, error == null ? null : truncate(error), Timestamp.from(Instant.now()),
                jobId);
    }

    /** 重新排队：保留累计成功数，清空错误与租约，等下一轮认领。 */
    public void requeueJob(String jobId) {
        jdbc.update("UPDATE image_generation_job SET status = 'PENDING', available_at = ?, lease_until = NULL, "
                        + "last_error = NULL, updated_at = ? WHERE id = ?",
                Timestamp.from(Instant.now()), Timestamp.from(Instant.now()), jobId);
    }

    public void updateGeneration(String generationId, String status, int succeededCount, long settledGrain) {
        jdbc.update("UPDATE image_generation SET status = ?, succeeded_count = ?, settled_grain = ?, updated_at = ? "
                        + "WHERE id = ?",
                status, succeededCount, settledGrain, Timestamp.from(Instant.now()), generationId);
    }

    public List<OutputRow> outputs(String jobId) {
        return jdbc.query("SELECT id, original_name, width, height, output_no, created_at FROM media_asset "
                        + "WHERE creation_job_id = ? ORDER BY output_no",
                (rs, rowNum) -> new OutputRow(rs.getString(1), rs.getString(2),
                        rs.getObject(3, Integer.class), rs.getObject(4, Integer.class),
                        rs.getInt(5), rs.getTimestamp(6).toInstant()), jobId);
    }

    private String generationSql() {
        return "SELECT id, tenant_id, project_id, prompt, negative_prompt, spec, mode, image_count, group_id, "
                + "reference_asset_ids, status, succeeded_count, estimated_grain, reserved_grain, settled_grain, "
                + "created_by, created_at, updated_at FROM image_generation";
    }

    private RowMapper<ImageGeneration> generationMapper() {
        return (rs, rowNum) -> new ImageGeneration(rs.getString(1), rs.getString(2), rs.getString(3),
                rs.getString(4), rs.getString(5), rs.getString(6), rs.getString(7), rs.getInt(8),
                rs.getString(9), splitIds(rs.getString(10)), rs.getString(11), rs.getInt(12),
                rs.getLong(13), rs.getLong(14), rs.getLong(15), rs.getString(16),
                rs.getTimestamp(17).toInstant(),
                rs.getTimestamp(18) == null ? null : rs.getTimestamp(18).toInstant());
    }

    private String jobSql() {
        return "SELECT id, generation_id, tenant_id, project_id, requested_count, succeeded_count, status, "
                + "attempts, available_at, lease_until, last_error, created_at, updated_at FROM image_generation_job";
    }

    private RowMapper<ImageGenerationJob> jobMapper() {
        return (rs, rowNum) -> new ImageGenerationJob(rs.getString(1), rs.getString(2), rs.getString(3),
                rs.getString(4), rs.getInt(5), rs.getInt(6), rs.getString(7), rs.getInt(8),
                rs.getTimestamp(9).toInstant(),
                rs.getTimestamp(10) == null ? null : rs.getTimestamp(10).toInstant(),
                rs.getString(11), rs.getTimestamp(12).toInstant(),
                rs.getTimestamp(13) == null ? null : rs.getTimestamp(13).toInstant());
    }

    private static String joinIds(List<String> ids) {
        if (ids == null || ids.isEmpty()) {
            return null;
        }
        return String.join(",", ids);
    }

    private static List<String> splitIds(String joined) {
        if (joined == null || joined.isBlank()) {
            return List.of();
        }
        List<String> ids = new ArrayList<>(Arrays.asList(joined.split(",")));
        return ids.stream().map(String::trim).filter(id -> !id.isEmpty()).toList();
    }

    private static String truncate(String message) {
        return message.length() > 255 ? message.substring(0, 255) : message;
    }
}
