package cn.itence.geo.mix;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** 快速成片任务存取：单表兼队列，租约过期的执行中任务可被其他 Worker 收回。 */
@Component
public class VideoMixTaskRepository {

    private final JdbcTemplate jdbc;
    private final long leaseSeconds;

    public VideoMixTaskRepository(JdbcTemplate jdbc,
                                  @Value("${geo.video.lease-seconds:300}") long leaseSeconds) {
        this.jdbc = jdbc;
        this.leaseSeconds = leaseSeconds;
    }

    public void insert(VideoMixTask task) {
        jdbc.update("INSERT INTO video_mix_task (id, tenant_id, project_id, title, script, subtitle_enabled, "
                        + "duration_seconds, spec, clip_asset_ids, output_group_id, status, output_asset_id, "
                        + "estimated_grain, reserved_grain, settled_grain, attempts, available_at, lease_until, "
                        + "last_error, created_by, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                task.id(), task.tenantId(), task.projectId(), task.title(), task.script(),
                task.subtitleEnabled(), task.durationSeconds(), task.spec(), task.clipAssetIds(),
                task.outputGroupId(), task.status(), task.outputAssetId(), task.estimatedGrain(),
                task.reservedGrain(), task.settledGrain(), task.attempts(), Timestamp.from(task.availableAt()),
                task.leaseUntil() == null ? null : Timestamp.from(task.leaseUntil()), task.lastError(),
                task.createdBy(), Timestamp.from(task.createdAt()), Timestamp.from(task.updatedAt()));
    }

    public Optional<VideoMixTask> find(String id) {
        return jdbc.query(sql() + " WHERE id = ?", mapper(), id).stream().findFirst();
    }

    public List<VideoMixTask> list(String tenantId, String projectId, int limit) {
        return jdbc.query(sql() + " WHERE tenant_id = ? AND project_id = ? ORDER BY created_at DESC LIMIT ?",
                mapper(), tenantId, projectId, limit);
    }

    /** 认领：待处理且到点，或租约已过期的执行中任务。 */
    @Transactional
    public Optional<VideoMixTask> claimNext() {
        Instant now = Instant.now();
        List<String> ids = jdbc.query(
                "SELECT id FROM video_mix_task "
                        + "WHERE (status = 'PENDING' AND available_at <= ?) "
                        + "OR (status = 'RUNNING' AND lease_until IS NOT NULL AND lease_until < ?) "
                        + "ORDER BY created_at LIMIT 1 FOR UPDATE SKIP LOCKED",
                (rs, rowNum) -> rs.getString(1), Timestamp.from(now), Timestamp.from(now));
        if (ids.isEmpty()) {
            return Optional.empty();
        }
        String id = ids.get(0);
        jdbc.update("UPDATE video_mix_task SET status = 'RUNNING', attempts = attempts + 1, lease_until = ?, "
                + "updated_at = ? WHERE id = ?", Timestamp.from(now.plusSeconds(leaseSeconds)),
                Timestamp.from(now), id);
        return find(id);
    }

    public void complete(String id, String status, String outputAssetId, long settledGrain, String error) {
        jdbc.update("UPDATE video_mix_task SET status = ?, output_asset_id = ?, settled_grain = ?, last_error = ?, "
                        + "lease_until = NULL, updated_at = ? WHERE id = ?",
                status, outputAssetId, settledGrain, truncate(error), Timestamp.from(Instant.now()), id);
    }

    public void requeue(String id) {
        Instant now = Instant.now();
        jdbc.update("UPDATE video_mix_task SET status = 'PENDING', available_at = ?, lease_until = NULL, "
                + "last_error = NULL, updated_at = ? WHERE id = ?",
                Timestamp.from(now), Timestamp.from(now), id);
    }

    private String sql() {
        return "SELECT id, tenant_id, project_id, title, script, subtitle_enabled, duration_seconds, spec, "
                + "clip_asset_ids, output_group_id, status, output_asset_id, estimated_grain, reserved_grain, "
                + "settled_grain, attempts, available_at, lease_until, last_error, created_by, created_at, "
                + "updated_at FROM video_mix_task";
    }

    private RowMapper<VideoMixTask> mapper() {
        return (rs, rowNum) -> new VideoMixTask(rs.getString(1), rs.getString(2), rs.getString(3),
                rs.getString(4), rs.getString(5), rs.getBoolean(6), rs.getInt(7), rs.getString(8),
                rs.getString(9), rs.getString(10), rs.getString(11), rs.getString(12), rs.getLong(13),
                rs.getLong(14), rs.getLong(15), rs.getInt(16), rs.getTimestamp(17).toInstant(),
                rs.getTimestamp(18) == null ? null : rs.getTimestamp(18).toInstant(),
                rs.getString(19), rs.getString(20), rs.getTimestamp(21).toInstant(),
                rs.getTimestamp(22) == null ? null : rs.getTimestamp(22).toInstant());
    }

    private String truncate(String message) {
        if (message == null) {
            return null;
        }
        return message.length() > 255 ? message.substring(0, 255) : message;
    }
}
