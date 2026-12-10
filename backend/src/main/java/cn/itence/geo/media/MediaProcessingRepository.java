package cn.itence.geo.media;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 素材处理队列存取（设计文档 §5、§11）：认领走 FOR UPDATE SKIP LOCKED 加租约，
 * 同素材同时只允许一个未完成任务，由生成列唯一索引兜底。
 */
@Component
public class MediaProcessingRepository {

    private static final String COLUMNS = "id, tenant_id, project_id, asset_id, kind, status, attempts, "
            + "available_at, claimed_at, lease_expires_at, last_error, created_by, created_at, updated_at";

    private final JdbcTemplate jdbc;

    public MediaProcessingRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 排一个任务；同一素材已有未完成任务时不重复排队，返回已有任务 ID。 */
    public Optional<String> enqueue(String tenantId, String projectId, String assetId, String kind,
                                    String createdBy, Instant now) {
        String id = UUID.randomUUID().toString();
        try {
            jdbc.update("INSERT INTO media_processing_job (id, tenant_id, project_id, asset_id, kind, status, "
                            + "attempts, available_at, created_by, created_at, updated_at) "
                            + "VALUES (?, ?, ?, ?, ?, 'PENDING', 0, ?, ?, ?, ?)",
                    id, tenantId, projectId, assetId, kind, Timestamp.from(now), createdBy,
                    Timestamp.from(now), Timestamp.from(now));
            return Optional.of(id);
        } catch (DuplicateKeyException duplicate) {
            return findActive(assetId);
        }
    }

    public Optional<String> findActive(String assetId) {
        return jdbc.query("SELECT id FROM media_processing_job WHERE asset_id = ? "
                        + "AND status IN ('PENDING', 'RUNNING') ORDER BY created_at LIMIT 1",
                (rs, rowNum) -> rs.getString(1), assetId).stream().findFirst();
    }

    public Optional<MediaProcessingJob> find(String jobId) {
        return jdbc.query("SELECT " + COLUMNS + " FROM media_processing_job WHERE id = ?", mapper(), jobId)
                .stream().findFirst();
    }

    /**
     * 认领一批到期任务：先把租约过期而未完成的任务放回队列（超过次数上限直接置失败），
     * 再锁定、置 RUNNING、累加尝试次数并写租约。
     */
    @Transactional
    public List<MediaProcessingJob> claim(int limit, Duration lease, int maxAttempts, Instant now) {
        Timestamp at = Timestamp.from(now);
        jdbc.update("UPDATE media_processing_job SET status = IF(attempts >= ?, 'FAILED', 'PENDING'), "
                        + "last_error = IF(attempts >= ?, COALESCE(last_error, '处理租约超时'), last_error), "
                        + "lease_expires_at = NULL, updated_at = ? "
                        + "WHERE status = 'RUNNING' AND lease_expires_at IS NOT NULL AND lease_expires_at < ?",
                maxAttempts, maxAttempts, at, at);
        List<String> ids = jdbc.query("SELECT id FROM media_processing_job "
                        + "WHERE status = 'PENDING' AND available_at <= ? ORDER BY available_at, id LIMIT ? "
                        + "FOR UPDATE SKIP LOCKED",
                (rs, rowNum) -> rs.getString(1), at, limit);
        Timestamp leaseUntil = Timestamp.from(now.plus(lease));
        for (String id : ids) {
            jdbc.update("UPDATE media_processing_job SET status = 'RUNNING', attempts = attempts + 1, "
                            + "claimed_at = ?, lease_expires_at = ?, updated_at = ? "
                            + "WHERE id = ? AND status = 'PENDING'",
                    at, leaseUntil, at, id);
        }
        return ids.stream().map(this::find).flatMap(Optional::stream).toList();
    }

    /** 处理前把租约续到 now+lease；任务已被重新认领（attempts 不符）时返回 false。 */
    public boolean extendLease(String jobId, int attempts, Duration lease, Instant now) {
        return jdbc.update("UPDATE media_processing_job SET lease_expires_at = ?, updated_at = ? "
                        + "WHERE id = ? AND status = 'RUNNING' AND attempts = ?",
                Timestamp.from(now.plus(lease)), Timestamp.from(now), jobId, attempts) == 1;
    }

    /**
     * 完成一个任务。带上认领时的尝试次数做守卫：租约过期被其他 Worker 重新认领后，
     * 旧 Worker 的完成/失败写入会落空，避免把新一次尝试的结果覆盖掉。
     */
    public boolean complete(String jobId, int attempts, Instant now) {
        return jdbc.update("UPDATE media_processing_job SET status = 'READY', lease_expires_at = NULL, "
                        + "last_error = NULL, updated_at = ? "
                        + "WHERE id = ? AND status = 'RUNNING' AND attempts = ?",
                Timestamp.from(now), jobId, attempts) == 1;
    }

    /** 失败处理：未到次数上限就退避重排，到上限置 FAILED；同样按认领次数守卫。 */
    public boolean fail(MediaProcessingJob job, String error, int maxAttempts, Duration backoff, Instant now) {
        String guard = " AND status = 'RUNNING' AND attempts = ?";
        if (job.attempts() >= maxAttempts) {
            return jdbc.update("UPDATE media_processing_job SET status = 'FAILED', lease_expires_at = NULL, "
                            + "last_error = ?, updated_at = ? WHERE id = ?" + guard,
                    error, Timestamp.from(now), job.id(), job.attempts()) == 1;
        }
        Instant next = now.plus(backoff.multipliedBy(Math.max(job.attempts(), 1)));
        return jdbc.update("UPDATE media_processing_job SET status = 'PENDING', available_at = ?, "
                        + "lease_expires_at = NULL, last_error = ?, updated_at = ? WHERE id = ?" + guard,
                Timestamp.from(next), error, Timestamp.from(now), job.id(), job.attempts()) == 1;
    }

    public Map<String, Long> countsByStatus(String tenantId) {
        Map<String, Long> counts = new LinkedHashMap<>();
        jdbc.query("SELECT status, COUNT(*) FROM media_processing_job WHERE tenant_id = ? GROUP BY status",
                rs -> {
                    while (rs.next()) {
                        counts.put(rs.getString(1), rs.getLong(2));
                    }
                    return null;
                }, tenantId);
        return counts;
    }

    public Optional<Instant> oldestPending(String tenantId) {
        return jdbc.queryForList("SELECT MIN(available_at) FROM media_processing_job "
                        + "WHERE tenant_id = ? AND status = 'PENDING'", Timestamp.class, tenantId)
                .stream().filter(java.util.Objects::nonNull).findFirst().map(Timestamp::toInstant);
    }

    public long countForAsset(String assetId) {
        Long value = jdbc.queryForObject("SELECT COUNT(*) FROM media_processing_job WHERE asset_id = ?",
                Long.class, assetId);
        return value == null ? 0 : value;
    }

    private RowMapper<MediaProcessingJob> mapper() {
        return (rs, rowNum) -> new MediaProcessingJob(
                rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5),
                rs.getString(6), rs.getInt(7), rs.getTimestamp(8).toInstant(),
                rs.getTimestamp(9) == null ? null : rs.getTimestamp(9).toInstant(),
                rs.getTimestamp(10) == null ? null : rs.getTimestamp(10).toInstant(),
                rs.getString(11), rs.getString(12), rs.getTimestamp(13).toInstant(),
                rs.getTimestamp(14).toInstant());
    }
}
