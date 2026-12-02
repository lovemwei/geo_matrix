package cn.itence.geo.publishing;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** 预览与发布项存取。 */
@Component
public class PreviewRepository {

    private final JdbcTemplate jdbc;

    public PreviewRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record PreviewRow(String id, String tenantId, String projectId, String planId, int planRevision,
                             String timezone, String status, int candidateCount, int conflictCount,
                             String candidatesJson, String createdBy, Instant createdAt, Instant expiresAt) {
    }

    public record ItemRow(String id, String tenantId, String projectId, String planId, String previewId,
                          String draftId, String draftRevisionId, int draftVersion, String channelAccountId,
                          String contentType, Instant scheduledAt, java.time.LocalDateTime scheduledLocal,
                          String timezone, String status) {
    }

    public void insertPreview(PreviewRow row) {
        jdbc.update("INSERT INTO publish_preview (id, tenant_id, project_id, plan_id, plan_revision, timezone, "
                        + "status, candidate_count, conflict_count, candidates, created_by, created_at, expires_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                row.id(), row.tenantId(), row.projectId(), row.planId(), row.planRevision(), row.timezone(),
                row.status(), row.candidateCount(), row.conflictCount(), row.candidatesJson(), row.createdBy(),
                Timestamp.from(row.createdAt()), Timestamp.from(row.expiresAt()));
    }

    public Optional<PreviewRow> findPreview(String previewId) {
        List<PreviewRow> rows = jdbc.query("SELECT id, tenant_id, project_id, plan_id, plan_revision, timezone, "
                        + "status, candidate_count, conflict_count, candidates, created_by, created_at, expires_at "
                        + "FROM publish_preview WHERE id = ?",
                (rs, rowNum) -> new PreviewRow(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getInt(5), rs.getString(6), rs.getString(7), rs.getInt(8), rs.getInt(9),
                        rs.getString(10), rs.getString(11), rs.getTimestamp(12).toInstant(),
                        rs.getTimestamp(13).toInstant()),
                previewId);
        return rows.stream().findFirst();
    }

    public List<PreviewRow> listPreviews(String planId) {
        return jdbc.query("SELECT id, tenant_id, project_id, plan_id, plan_revision, timezone, status, "
                        + "candidate_count, conflict_count, candidates, created_by, created_at, expires_at "
                        + "FROM publish_preview WHERE plan_id = ? ORDER BY created_at DESC LIMIT 20",
                (rs, rowNum) -> new PreviewRow(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getInt(5), rs.getString(6), rs.getString(7), rs.getInt(8), rs.getInt(9),
                        rs.getString(10), rs.getString(11), rs.getTimestamp(12).toInstant(),
                        rs.getTimestamp(13).toInstant()),
                planId);
    }

    public void updatePreviewStatus(String previewId, String status) {
        jdbc.update("UPDATE publish_preview SET status = ? WHERE id = ?", status, previewId);
    }

    public void insertItem(ItemRow row) {
        jdbc.update("INSERT INTO publish_item (id, tenant_id, project_id, plan_id, preview_id, draft_id, "
                        + "draft_revision_id, draft_version, channel_account_id, content_type, scheduled_at, "
                        + "scheduled_local, timezone, status, attempts, created_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0, ?)",
                row.id(), row.tenantId(), row.projectId(), row.planId(), row.previewId(), row.draftId(),
                row.draftRevisionId(), row.draftVersion(), row.channelAccountId(), row.contentType(),
                Timestamp.from(row.scheduledAt()), Timestamp.valueOf(row.scheduledLocal()), row.timezone(),
                row.status(), Timestamp.from(Instant.now()));
    }

    private static final String ITEM_COLUMNS = "id, tenant_id, project_id, plan_id, preview_id, draft_id, "
            + "draft_revision_id, draft_version, channel_account_id, content_type, scheduled_at, scheduled_local, "
            + "timezone, status";

    private static final String RECORD_STATUS = "CASE WHEN i.status = 'PENDING' AND p.mode = 'MANUAL' "
            + "AND i.scheduled_at <= UTC_TIMESTAMP(6) "
            + "AND (p.status NOT IN ('PAUSED', 'STOPPED') OR i.scheduled_at <= p.updated_at) "
            + "THEN 'MANUAL_REQUIRED' ELSE i.status END";

    private static final String RECORD_BUCKET = """
            CASE
                WHEN i.status = 'SUCCEEDED' AND p.mode = 'MANUAL' THEN 'CONFIRMED'
                WHEN i.status = 'SUCCEEDED' THEN 'SIMULATED'
                WHEN i.status = 'UNKNOWN' THEN 'UNKNOWN'
                WHEN i.status IN ('FAILED', 'BLOCKED') THEN 'EXCEPTION'
                WHEN (%s) = 'MANUAL_REQUIRED' THEN 'MANUAL'
                WHEN i.status IN ('PENDING', 'RUNNING', 'QUEUED', 'LEASED', 'DISPATCHING',
                                  'SUBMITTED', 'RETRY_WAIT') THEN 'PENDING'
                ELSE 'OTHER'
            END
            """.formatted(RECORD_STATUS);
    private static final String RECORD_FROM = " FROM publish_item i JOIN publish_plan p ON p.id = i.plan_id "
            + "AND p.tenant_id = i.tenant_id AND p.project_id = i.project_id "
            + "JOIN channel_account a ON a.id = i.channel_account_id "
            + "AND a.tenant_id = i.tenant_id AND a.project_id = i.project_id "
            + "JOIN content_revision r ON r.id = i.draft_revision_id AND r.draft_id = i.draft_id "
            + "AND r.tenant_id = i.tenant_id AND r.project_id = i.project_id";

    enum RecordBucket {
        CONFIRMED, SIMULATED, PENDING, MANUAL, EXCEPTION, UNKNOWN, OTHER
    }

    record RecordFilter(String tenantId, String projectId, Instant from, Instant until,
                        String status, String contentType, RecordBucket bucket) {
    }

    public record ClaimedItem(String id, String tenantId, String projectId, String planId, String draftId,
                              String draftRevisionId, int draftVersion, String channelAccountId,
                              String contentType, Instant scheduledAt, int attempts) {
    }

    public record AttemptRow(int attemptNo, String result, String externalId, String receiptUrl, String receiptNote,
                             String error, Instant startedAt, Instant finishedAt) {
    }

    public record ItemDetail(String id, String planId, String planName, String mode, String draftId,
                             String draftTitle, int draftVersion, String accountId, String accountName,
                             String channel, String contentType, Instant scheduledAt, String scheduledLocal,
                             String status, int attempts, String lastError, Instant finishedAt,
                             String receiptUrl, String externalId, String purpose) {
    }

    private org.springframework.jdbc.core.RowMapper<ItemRow> itemMapper() {
        return (rs, rowNum) -> new ItemRow(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                rs.getString(5), rs.getString(6), rs.getString(7), rs.getInt(8), rs.getString(9),
                rs.getString(10), rs.getTimestamp(11).toInstant(),
                rs.getTimestamp(12).toLocalDateTime(), rs.getString(13), rs.getString(14));
    }

    public List<ItemRow> listItems(String planId) {
        return jdbc.query("SELECT " + ITEM_COLUMNS + " FROM publish_item WHERE plan_id = ? ORDER BY scheduled_at",
                itemMapper(), planId);
    }

    public Optional<ItemRow> findItem(String itemId) {
        return jdbc.query("SELECT " + ITEM_COLUMNS + " FROM publish_item WHERE id = ?", itemMapper(), itemId)
                .stream().findFirst();
    }

    /** 认领只锁发布项，计划动作与投递按计划行串行。 */
    public List<ClaimedItem> claimDue(int limit, Instant now) {
        return jdbc.query("SELECT i.id, i.tenant_id, i.project_id, i.plan_id, i.draft_id, i.draft_revision_id, "
                        + "i.draft_version, i.channel_account_id, i.content_type, i.scheduled_at, i.attempts "
                        + "FROM publish_item i JOIN publish_plan p ON p.id = i.plan_id "
                        + "WHERE i.status = 'PENDING' AND p.mode = 'SERVER_ON_DUE' AND i.scheduled_at <= ? "
                        + "AND p.status IN ('SCHEDULED', 'ACTIVE') "
                        + "ORDER BY i.scheduled_at, i.id LIMIT ? FOR UPDATE OF i SKIP LOCKED",
                (rs, rowNum) -> new ClaimedItem(rs.getString(1), rs.getString(2), rs.getString(3),
                        rs.getString(4), rs.getString(5), rs.getString(6), rs.getInt(7), rs.getString(8),
                        rs.getString(9), rs.getTimestamp(10).toInstant(), rs.getInt(11)),
                Timestamp.from(now), limit);
    }

    public void markRunning(String itemId, Instant now) {
        jdbc.update("UPDATE publish_item SET status = 'RUNNING', claimed_at = ?, updated_at = ?, "
                + "attempts = attempts + 1 WHERE id = ?", Timestamp.from(now), Timestamp.from(now), itemId);
    }

    boolean lockClaim(ClaimedItem item) {
        return !jdbc.queryForList("SELECT id FROM publish_item WHERE id = ? AND plan_id = ? "
                        + "AND status = 'RUNNING' AND attempts = ? FOR UPDATE",
                String.class, item.id(), item.planId(), item.attempts() + 1).isEmpty();
    }

    int cancelPending(PublishPlan plan, Instant now) {
        boolean manual = "MANUAL".equals(plan.mode());
        String sql = "UPDATE publish_item SET status = 'CANCELED', last_error = '计划已停止', "
                + "finished_at = ?, updated_at = ? WHERE plan_id = ? AND status = 'PENDING'";
        if (manual) {
            Instant cutoff = "PAUSED".equals(plan.status()) ? plan.updatedAt() : now;
            return jdbc.update(sql + " AND scheduled_at > ?", Timestamp.from(now), Timestamp.from(now),
                    plan.id(), Timestamp.from(cutoff));
        }
        return jdbc.update(sql, Timestamp.from(now), Timestamp.from(now), plan.id());
    }

    public void markFinished(String itemId, String status, String lastError, Instant now) {
        jdbc.update("UPDATE publish_item SET status = ?, last_error = ?, finished_at = ?, updated_at = ? WHERE id = ?",
                status, lastError, Timestamp.from(now), Timestamp.from(now), itemId);
    }

    /** 人工回执不经认领，需要单独同步尝试次数，页面统计才一致。 */
    public void setAttempts(String itemId, int attempts) {
        jdbc.update("UPDATE publish_item SET attempts = ?, updated_at = ? WHERE id = ?",
                attempts, Timestamp.from(Instant.now()), itemId);
    }

    public void requeue(String itemId) {
        jdbc.update("UPDATE publish_item SET status = 'PENDING', last_error = NULL, finished_at = NULL, "
                + "updated_at = ? WHERE id = ?", Timestamp.from(Instant.now()), itemId);
    }

    public void insertAttempt(String id, String itemId, String tenantId, String projectId, int attemptNo,
                              String result, String externalId, String receiptUrl, String receiptNote,
                              String error, Instant startedAt, Instant finishedAt) {
        jdbc.update("INSERT INTO publish_attempt (id, item_id, tenant_id, project_id, attempt_no, result, external_id, "
                        + "receipt_url, receipt_note, error, started_at, finished_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                id, itemId, tenantId, projectId, attemptNo, result, externalId, receiptUrl, receiptNote, error,
                Timestamp.from(startedAt), Timestamp.from(finishedAt));
    }

    public int nextAttemptNo(String itemId) {
        Integer max = jdbc.queryForObject("SELECT COALESCE(MAX(attempt_no), 0) FROM publish_attempt WHERE item_id = ?",
                Integer.class, itemId);
        return (max == null ? 0 : max) + 1;
    }

    public List<AttemptRow> listAttempts(String itemId) {
        return jdbc.query("SELECT attempt_no, result, external_id, receipt_url, receipt_note, error, started_at, "
                        + "finished_at FROM publish_attempt WHERE item_id = ? ORDER BY attempt_no DESC",
                (rs, rowNum) -> new AttemptRow(rs.getInt(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getString(5), rs.getString(6), rs.getTimestamp(7).toInstant(),
                        rs.getTimestamp(8).toInstant()),
                itemId);
    }

    /** 计划完成度：未结束的项数与正在运行的数量决定计划状态。 */
    public int[] planCounts(String planId) {
        Integer open = jdbc.queryForObject("SELECT COUNT(*) FROM publish_item WHERE plan_id = ? "
                + "AND status IN ('PENDING', 'RUNNING', 'LEASED', 'DISPATCHING', 'SUBMITTED', 'UNKNOWN', "
                + "'BLOCKED', 'RETRY_WAIT', 'MANUAL_REQUIRED')", Integer.class, planId);
        Integer running = jdbc.queryForObject("SELECT COUNT(*) FROM publish_item WHERE plan_id = ? "
                + "AND status = 'RUNNING'", Integer.class, planId);
        Integer total = jdbc.queryForObject("SELECT COUNT(*) FROM publish_item WHERE plan_id = ?",
                Integer.class, planId);
        return new int[]{open == null ? 0 : open, running == null ? 0 : running, total == null ? 0 : total};
    }

    public String findItemProject(String itemId) {
        return jdbc.queryForObject("SELECT project_id FROM publish_item WHERE id = ?", String.class, itemId);
    }

    public ItemDetail findItemDetail(String itemId) {
        List<ItemDetail> rows = jdbc.query(detailSql() + " WHERE i.id = ?", detailMapper(), itemId);
        return rows.stream().findFirst().orElse(null);
    }

    private String detailSql() {
        return "SELECT i.id, i.plan_id, p.name, p.mode, i.draft_id, r.title, i.draft_version, "
                + "i.channel_account_id, a.display_name, a.channel, i.content_type, i.scheduled_at, "
                + "i.scheduled_local, " + RECORD_STATUS + ", i.attempts, i.last_error, i.finished_at, "
                + "(SELECT pa.receipt_url FROM publish_attempt pa WHERE pa.item_id = i.id "
                + "ORDER BY pa.attempt_no DESC LIMIT 1), "
                + "(SELECT pa.external_id FROM publish_attempt pa WHERE pa.item_id = i.id "
                + "ORDER BY pa.attempt_no DESC LIMIT 1), p.purpose" + RECORD_FROM;
    }

    private org.springframework.jdbc.core.RowMapper<ItemDetail> detailMapper() {
        return (rs, rowNum) -> new ItemDetail(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                rs.getString(5), rs.getString(6), rs.getInt(7), rs.getString(8), rs.getString(9), rs.getString(10),
                rs.getString(11), rs.getTimestamp(12).toInstant(),
                rs.getTimestamp(13).toLocalDateTime().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")),
                rs.getString(14), rs.getInt(15), rs.getString(16),
                rs.getTimestamp(17) == null ? null : rs.getTimestamp(17).toInstant(), rs.getString(18),
                rs.getString(19), rs.getString(20));
    }

    List<ItemDetail> listDetails(RecordFilter filter, ItemRow before, int limit) {
        StringBuilder sql = new StringBuilder(detailSql());
        List<Object> args = new ArrayList<>();
        appendRecordFilter(sql, args, filter);
        if (before != null) {
            sql.append(" AND (i.scheduled_at < ? OR (i.scheduled_at = ? AND i.id < ?))");
            Timestamp scheduledAt = Timestamp.from(before.scheduledAt());
            args.addAll(List.of(scheduledAt, scheduledAt, before.id()));
        }
        sql.append(" ORDER BY i.scheduled_at DESC, i.id DESC LIMIT ?");
        args.add(limit);
        return jdbc.query(sql.toString(), detailMapper(), args.toArray());
    }

    Map<RecordBucket, Long> countDetails(RecordFilter filter) {
        StringBuilder sql = new StringBuilder("SELECT ").append(RECORD_BUCKET)
                .append(" AS bucket, COUNT(*)").append(RECORD_FROM);
        List<Object> args = new ArrayList<>();
        appendRecordFilter(sql, args, filter);
        sql.append(" GROUP BY bucket");
        return jdbc.query(sql.toString(), rs -> {
            Map<RecordBucket, Long> counts = new java.util.EnumMap<>(RecordBucket.class);
            while (rs.next()) {
                counts.put(RecordBucket.valueOf(rs.getString(1)), rs.getLong(2));
            }
            return counts;
        }, args.toArray());
    }

    private void appendRecordFilter(StringBuilder sql, List<Object> args, RecordFilter filter) {
        sql.append(" WHERE i.tenant_id = ? AND i.project_id = ?");
        args.addAll(List.of(filter.tenantId(), filter.projectId()));
        if (filter.status() != null) {
            sql.append(" AND ").append(RECORD_STATUS).append(" = ?");
            args.add(filter.status());
        }
        if (filter.contentType() != null) {
            sql.append(" AND i.content_type = ?");
            args.add(filter.contentType());
        }
        if (filter.bucket() != null) {
            sql.append(" AND (").append(RECORD_BUCKET).append(") = ?");
            args.add(filter.bucket().name());
        }
        if (filter.from() != null) {
            sql.append(" AND ((i.status = 'SUCCEEDED' AND i.finished_at >= ? AND i.finished_at < ?)")
                    .append(" OR (i.status <> 'SUCCEEDED' AND i.scheduled_at >= ? AND i.scheduled_at < ?))");
            Timestamp from = Timestamp.from(filter.from());
            Timestamp until = Timestamp.from(filter.until());
            args.addAll(List.of(from, until, from, until));
        }
    }

    public List<ItemRow> listItemsByProject(String tenantId, String projectId, String status) {
        StringBuilder sql = new StringBuilder("SELECT " + ITEM_COLUMNS
                + " FROM publish_item WHERE tenant_id = ? AND project_id = ?");
        List<Object> args = new ArrayList<>(List.of(tenantId, projectId));
        if (status != null) {
            sql.append(" AND status = ?");
            args.add(status);
        }
        sql.append(" ORDER BY scheduled_at LIMIT 500");
        return jdbc.query(sql.toString(), itemMapper(), args.toArray());
    }
}
