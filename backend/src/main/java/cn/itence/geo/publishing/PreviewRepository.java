package cn.itence.geo.publishing;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** 预览与发布项存取；承担租约、发送许可、回执去重与凭证存储。 */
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
                          String timezone, String status, int leaseEpoch, String leaseOwner,
                          Instant leaseExpiresAt, String externalBusinessKey, Instant dispatchedAt,
                          Instant publishedAt, Instant retryAfter) {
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
            + "timezone, status, lease_epoch, lease_owner, lease_expires_at, external_business_key, "
            + "dispatched_at, published_at, retry_after";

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
                              String contentType, Instant scheduledAt, int attempts, int leaseEpoch) {
    }

    public record AttemptInput(String id, String itemId, String tenantId, String projectId, int attemptNo,
                               String result, String externalId, String receiptUrl, String receiptNote,
                               String error, String eventId, String channel, Integer leaseEpoch,
                               Instant startedAt, Instant finishedAt) {
    }

    public record AttemptRow(int attemptNo, String result, String externalId, String receiptUrl, String receiptNote,
                             String error, String eventId, String channel, Integer leaseEpoch,
                             Instant startedAt, Instant finishedAt) {
    }

    public record ItemDetail(String id, String planId, String planName, String mode, String draftId,
                             String draftTitle, int draftVersion, String accountId, String accountName,
                             String channel, String contentType, Instant scheduledAt, String scheduledLocal,
                             String status, int attempts, String lastError, Instant finishedAt,
                             Instant publishedAt, String receiptUrl, String externalId, String purpose,
                             int searchEvidenceCount) {
    }

    public record EvidenceRow(String id, String tenantId, String projectId, String itemId, String kind,
                              String keyword, String channel, String region, Instant capturedAt, String source,
                              String note, String objectKey, String createdBy, Instant createdAt) {
    }

    private org.springframework.jdbc.core.RowMapper<ItemRow> itemMapper() {
        return (rs, rowNum) -> new ItemRow(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                rs.getString(5), rs.getString(6), rs.getString(7), rs.getInt(8), rs.getString(9),
                rs.getString(10), rs.getTimestamp(11).toInstant(),
                rs.getTimestamp(12).toLocalDateTime(), rs.getString(13), rs.getString(14),
                rs.getInt(15), rs.getString(16),
                rs.getTimestamp(17) == null ? null : rs.getTimestamp(17).toInstant(),
                rs.getString(18),
                rs.getTimestamp(19) == null ? null : rs.getTimestamp(19).toInstant(),
                rs.getTimestamp(20) == null ? null : rs.getTimestamp(20).toInstant(),
                rs.getTimestamp(21) == null ? null : rs.getTimestamp(21).toInstant());
    }

    public List<ItemRow> listItems(String planId) {
        return jdbc.query("SELECT " + ITEM_COLUMNS + " FROM publish_item WHERE plan_id = ? ORDER BY scheduled_at",
                itemMapper(), planId);
    }

    public Optional<ItemRow> findItem(String itemId) {
        return jdbc.query("SELECT " + ITEM_COLUMNS + " FROM publish_item WHERE id = ?", itemMapper(), itemId)
                .stream().findFirst();
    }

    /**
     * 原子认领：对到期发布项加行锁（SKIP LOCKED），写租约代数、过期时间与待开始的尝试。
     * 租约过期且没有发送许可时可被再次认领。
     */
    public List<ClaimedItem> claimDue(int limit, Instant now, Duration ttl, String owner) {
        List<ClaimedItem> rows = jdbc.query("SELECT i.id, i.tenant_id, i.project_id, i.plan_id, i.draft_id, "
                        + "i.draft_revision_id, i.draft_version, i.channel_account_id, i.content_type, i.scheduled_at, "
                        + "i.attempts, i.lease_epoch FROM publish_item i JOIN publish_plan p ON p.id = i.plan_id "
                        + "WHERE i.status = 'PENDING' AND p.mode = 'SERVER_ON_DUE' AND i.scheduled_at <= ? "
                        + "AND p.status IN ('SCHEDULED', 'ACTIVE') "
                        + "ORDER BY i.scheduled_at, i.id LIMIT ? FOR UPDATE OF i SKIP LOCKED",
                (rs, rowNum) -> new ClaimedItem(rs.getString(1), rs.getString(2), rs.getString(3),
                        rs.getString(4), rs.getString(5), rs.getString(6), rs.getInt(7), rs.getString(8),
                        rs.getString(9), rs.getTimestamp(10).toInstant(), rs.getInt(11), rs.getInt(12)),
                Timestamp.from(now), limit);
        List<ClaimedItem> claimed = new ArrayList<>();
        for (ClaimedItem row : rows) {
            int attemptNo = row.attempts() + 1;
            int epoch = row.leaseEpoch() + 1;
            int updated = jdbc.update("UPDATE publish_item SET status = 'LEASED', lease_owner = ?, lease_epoch = ?, "
                            + "lease_expires_at = ?, attempts = ?, dispatched_at = NULL, external_business_key = NULL, "
                            + "updated_at = ? "
                            + "WHERE id = ? AND status = 'PENDING' AND lease_epoch = ?",
                    owner, epoch, Timestamp.from(now.plus(ttl)), attemptNo, Timestamp.from(now), row.id(),
                    row.leaseEpoch());
            if (updated == 1) {
                insertAttempt(new AttemptInput(UUID.randomUUID().toString(), row.id(), row.tenantId(),
                        row.projectId(), attemptNo, "LEASED", null, null, null, null, null, null, epoch, now, null));
                claimed.add(new ClaimedItem(row.id(), row.tenantId(), row.projectId(), row.planId(), row.draftId(),
                        row.draftRevisionId(), row.draftVersion(), row.channelAccountId(), row.contentType(),
                        row.scheduledAt(), attemptNo, epoch));
            }
        }
        return claimed;
    }

    /** 首次开始发送：原子写发送许可、稳定外部业务键与 DISPATCHING，重复调用不重复授权。 */
    public boolean beginDispatch(String itemId, int leaseEpoch, String businessKey, Instant now, Duration ttl) {
        int updated = jdbc.update("UPDATE publish_item SET status = 'DISPATCHING', external_business_key = ?, "
                        + "dispatched_at = ?, lease_expires_at = ?, updated_at = ? "
                        + "WHERE id = ? AND status = 'LEASED' AND lease_epoch = ? AND lease_expires_at > ?",
                businessKey, Timestamp.from(now), Timestamp.from(now.plus(ttl)), Timestamp.from(now), itemId,
                leaseEpoch, Timestamp.from(now));
        if (updated == 1) {
            jdbc.update("UPDATE publish_attempt SET result = 'DISPATCHING', started_at = COALESCE(started_at, ?) "
                            + "WHERE item_id = ? AND lease_epoch = ? AND result = 'LEASED'",
                    Timestamp.from(now), itemId, leaseEpoch);
        }
        return updated == 1;
    }

    /** 成功回执：事件去重后更新本次租约尝试，写作品发布时间。 */
    public boolean reportSuccess(ClaimedItem item, String eventId, String externalId, String receiptUrl, String note,
                                 Instant publishedAt, Instant now) {
        if (findAttemptByEvent(item.id(), eventId).isPresent()) {
            return false;
        }
        int updated = jdbc.update("UPDATE publish_item SET status = 'SUCCEEDED', published_at = ?, finished_at = ?, "
                        + "last_error = NULL, lease_owner = NULL, lease_expires_at = NULL, retry_after = NULL, "
                        + "updated_at = ? WHERE id = ? AND lease_epoch = ? "
                        + "AND status IN ('DISPATCHING', 'SUBMITTED', 'UNKNOWN')",
                publishedAt == null ? null : Timestamp.from(publishedAt), Timestamp.from(now), Timestamp.from(now),
                item.id(), item.leaseEpoch());
        if (updated == 1) {
            updateAttemptOutcome(item.id(), item.leaseEpoch(), "SUCCEEDED", externalId, receiptUrl, note, null,
                    eventId, now, now);
        }
        return updated == 1;
    }

    /** 更新本次租约的尝试结果；无匹配尝试时按发布项补一条。 */
    public void updateAttemptOutcome(String itemId, int leaseEpoch, String result, String externalId,
                                     String receiptUrl, String receiptNote, String error, String eventId,
                                     Instant startedAt, Instant finishedAt) {
        int updated = jdbc.update("UPDATE publish_attempt SET result = ?, external_id = ?, receipt_url = ?, "
                        + "receipt_note = ?, error = ?, event_id = ?, started_at = COALESCE(started_at, ?), "
                        + "finished_at = ? WHERE item_id = ? AND lease_epoch = ? "
                        + "AND result IN ('LEASED', 'DISPATCHING', 'SUBMITTED', 'UNKNOWN')",
                result, externalId, receiptUrl, receiptNote, crop(error), eventId, Timestamp.from(startedAt),
                Timestamp.from(finishedAt), itemId, leaseEpoch);
        if (updated == 0) {
            Map<String, Object> row = jdbc.queryForMap("SELECT tenant_id, project_id, attempts FROM publish_item "
                    + "WHERE id = ?", itemId);
            int attemptNo = ((Number) row.get("attempts")).intValue() + 1;
            insertAttempt(new AttemptInput(UUID.randomUUID().toString(), itemId, (String) row.get("tenant_id"),
                    (String) row.get("project_id"), attemptNo, result, externalId, receiptUrl, receiptNote, crop(error),
                    eventId, null, leaseEpoch, startedAt, finishedAt));
            jdbc.update("UPDATE publish_item SET attempts = ?, updated_at = ? WHERE id = ?",
                    attemptNo, Timestamp.from(Instant.now()), itemId);
        }
    }

    /** 失败回执：按重试策略进入等待重试或明确失败。 */
    public boolean reportFailure(ClaimedItem item, String eventId, String error, Instant now, Instant retryAfter) {
        if (findAttemptByEvent(item.id(), eventId).isPresent()) {
            return false;
        }
        String result = retryAfter == null ? "FAILED" : "RETRY_WAIT";
        int updated = jdbc.update("UPDATE publish_item SET status = ?, last_error = ?, finished_at = ?, "
                        + "lease_owner = NULL, lease_expires_at = NULL, retry_after = ?, updated_at = ? "
                        + "WHERE id = ? AND lease_epoch = ? AND status IN ('DISPATCHING', 'SUBMITTED', 'UNKNOWN')",
                result, crop(error), Timestamp.from(now), retryAfter == null ? null : Timestamp.from(retryAfter),
                Timestamp.from(now), item.id(), item.leaseEpoch());
        if (updated == 1) {
            updateAttemptOutcome(item.id(), item.leaseEpoch(), result, null, null, null, error, eventId, now, now);
        }
        return updated == 1;
    }

    /** 发送许可已发放但结果不明：转待确认，禁止自动重发。 */
    public boolean reportUnknown(ClaimedItem item, String eventId, String error, Instant now) {
        if (findAttemptByEvent(item.id(), eventId).isPresent()) {
            return false;
        }
        int updated = jdbc.update("UPDATE publish_item SET status = 'UNKNOWN', last_error = ?, lease_owner = NULL, "
                        + "lease_expires_at = NULL, retry_after = NULL, updated_at = ? "
                        + "WHERE id = ? AND lease_epoch = ? AND status IN ('DISPATCHING', 'SUBMITTED')",
                crop(error), Timestamp.from(now), item.id(), item.leaseEpoch());
        if (updated == 1) {
            updateAttemptOutcome(item.id(), item.leaseEpoch(), "UNKNOWN", null, null, null, error, eventId, now, now);
        }
        return updated == 1;
    }

    /** 租约到期且没有发送许可：关闭尝试，重新排队等待认领。 */
    boolean releaseExpiredLease(String itemId, int leaseEpoch, boolean stopped, Instant now) {
        int updated = jdbc.update("UPDATE publish_item SET status = ?, lease_owner = NULL, "
                        + "lease_expires_at = NULL, last_error = ?, finished_at = ?, updated_at = ? "
                        + "WHERE id = ? AND status = 'LEASED' AND lease_epoch = ? AND lease_expires_at <= ?",
                stopped ? "CANCELED" : "PENDING", stopped ? "计划已停止" : null,
                stopped ? Timestamp.from(now) : null, Timestamp.from(now), itemId, leaseEpoch, Timestamp.from(now));
        if (updated == 1) {
            updateAttemptOutcome(itemId, leaseEpoch, "CANCELED", null, null, null,
                    "租约过期，未发送", null, now, now);
        }
        return updated == 1;
    }

    /** 无发送许可的过期租约：可安全释放并重新认领。 */
    List<Object[]> findExpiredLeases(String tenantId, Instant now) {
        return jdbc.query("SELECT id, lease_epoch, plan_id FROM publish_item "
                        + "WHERE status = 'LEASED' AND lease_expires_at <= ? AND (? IS NULL OR tenant_id = ?) "
                        + "ORDER BY plan_id, id LIMIT 100",
                (rs, rowNum) -> new Object[]{rs.getString(1), rs.getInt(2), rs.getString(3)},
                Timestamp.from(now), tenantId, tenantId);
    }

    /** 把超时未归的 DISPATCHING 项转待确认。 */
    int expireUnknown(String tenantId, Instant now, Duration threshold) {
        Timestamp cutoff = Timestamp.from(now.minus(threshold));
        List<Object[]> rows = jdbc.query("SELECT id, lease_epoch FROM publish_item WHERE status = 'DISPATCHING' "
                        + "AND (lease_expires_at <= ? OR (lease_expires_at IS NULL AND dispatched_at <= ?)) "
                        + "AND (? IS NULL OR tenant_id = ?) ORDER BY id LIMIT 100",
                (rs, rowNum) -> new Object[]{rs.getString(1), rs.getInt(2)},
                Timestamp.from(now), cutoff, tenantId, tenantId);
        int count = 0;
        String reason = "发送许可已发放但未取得回执，转待确认";
        for (Object[] row : rows) {
            String itemId = (String) row[0];
            int epoch = (Integer) row[1];
            int updated = jdbc.update("UPDATE publish_item SET status = 'UNKNOWN', last_error = ?, lease_owner = NULL, "
                            + "lease_expires_at = NULL, updated_at = ? "
                            + "WHERE id = ? AND status = 'DISPATCHING' AND lease_epoch = ? "
                            + "AND (lease_expires_at <= ? OR (lease_expires_at IS NULL AND dispatched_at <= ?))",
                    reason, Timestamp.from(now), itemId, epoch, Timestamp.from(now), cutoff);
            if (updated == 1) {
                updateAttemptOutcome(itemId, epoch, "UNKNOWN", null, null, null, reason, null, now, now);
                count++;
            }
        }
        return count;
    }

    /** 到点的等待重试项重新排队。 */
    int expireRetry(String tenantId, Instant now) {
        return jdbc.update("UPDATE publish_item i JOIN publish_plan p ON p.id = i.plan_id "
                        + "SET i.status = CASE WHEN p.status = 'STOPPED' THEN 'CANCELED' ELSE 'PENDING' END, "
                        + "i.last_error = CASE WHEN p.status = 'STOPPED' THEN '计划已停止' ELSE NULL END, "
                        + "i.finished_at = CASE WHEN p.status = 'STOPPED' THEN ? ELSE NULL END, "
                        + "i.retry_after = NULL, i.updated_at = ? "
                        + "WHERE i.status = 'RETRY_WAIT' AND i.retry_after <= ? "
                        + "AND p.status IN ('SCHEDULED', 'ACTIVE', 'STOPPED') AND (? IS NULL OR i.tenant_id = ?)",
                Timestamp.from(now), Timestamp.from(now), Timestamp.from(now), tenantId, tenantId);
    }

    /** 人工对账：把待确认项核为已发布或已失败，事件去重。 */
    public String reconcile(String itemId, String eventId, String conclusion, String externalId,
                            String receiptUrl, String note, Instant publishedAt, Instant now) {
        if (findAttemptByEvent(itemId, eventId).isPresent()) {
            return currentStatus(itemId);
        }
        Map<String, Object> row = jdbc.queryForMap("SELECT tenant_id, project_id, attempts FROM publish_item "
                + "WHERE id = ?", itemId);
        int attemptNo = ((Number) row.get("attempts")).intValue() + 1;
        boolean succeeded = "SUCCEEDED".equals(conclusion);
        insertAttempt(new AttemptInput(UUID.randomUUID().toString(), itemId, (String) row.get("tenant_id"),
                (String) row.get("project_id"), attemptNo, conclusion, externalId,
                receiptUrl, note, succeeded ? null : note, eventId, null, null, now, now));
        jdbc.update("UPDATE publish_item SET attempts = ? WHERE id = ?", attemptNo, itemId);
        jdbc.update("UPDATE publish_item SET status = ?, published_at = ?, finished_at = ?, last_error = ?, "
                        + "lease_owner = NULL, lease_expires_at = NULL, retry_after = NULL, updated_at = ? "
                        + "WHERE id = ? AND status = 'UNKNOWN'",
                conclusion, succeeded && publishedAt != null ? Timestamp.from(publishedAt) : null, Timestamp.from(now),
                succeeded ? null : crop(note), Timestamp.from(now), itemId);
        return conclusion;
    }

    boolean lockClaim(ClaimedItem item, Instant now) {
        return !jdbc.queryForList("SELECT id FROM publish_item WHERE id = ? AND plan_id = ? "
                        + "AND status = 'LEASED' AND lease_epoch = ? AND attempts = ? AND lease_expires_at > ? FOR UPDATE",
                String.class, item.id(), item.planId(), item.leaseEpoch(), item.attempts(), Timestamp.from(now)).isEmpty();
    }

    /** 监控：可执行队列里最旧的计划时点。 */
    public Optional<Instant> oldestDueScheduledAt(String tenantId, Instant now) {
        return jdbc.query("SELECT MIN(i.scheduled_at) FROM publish_item i JOIN publish_plan p "
                        + "ON p.id = i.plan_id AND p.tenant_id = i.tenant_id "
                        + "WHERE i.tenant_id = ? AND i.status IN ('PENDING', 'RETRY_WAIT') AND i.scheduled_at <= ? "
                        + "AND p.mode <> 'MANUAL' AND p.status IN ('SCHEDULED', 'ACTIVE')",
                (rs, rowNum) -> rs.getTimestamp(1) == null ? null : rs.getTimestamp(1).toInstant(),
                tenantId, Timestamp.from(now)).stream().filter(java.util.Objects::nonNull).findFirst();
    }

    /** 恢复自愈：把尝试次数对齐到实际最大尝试序号，返回修复数量。 */
    public int repairAttemptCounts(String tenantId) {
        return jdbc.update("UPDATE publish_item i SET i.attempts = "
                + "COALESCE((SELECT MAX(a.attempt_no) FROM publish_attempt a WHERE a.item_id = i.id), 0), "
                + "i.updated_at = ? WHERE i.tenant_id = ? AND i.attempts <> "
                + "COALESCE((SELECT MAX(a.attempt_no) FROM publish_attempt a WHERE a.item_id = i.id), 0)",
                Timestamp.from(Instant.now()), tenantId);
    }

    /** 恢复核验：尝试次数与最大尝试序号不一致的发布项数量。 */
    public long attemptMismatchCount(String tenantId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM publish_item i WHERE i.tenant_id = ? "
                + "AND i.attempts <> COALESCE((SELECT MAX(attempt_no) FROM publish_attempt a "
                + "WHERE a.item_id = i.id), 0)", Long.class, tenantId);
    }

    /** 监控：发布项状态分布。 */
    public Map<String, Long> statusCounts(String tenantId) {
        return jdbc.query("SELECT status, COUNT(*) FROM publish_item WHERE tenant_id = ? GROUP BY status",
                rs -> {
                    Map<String, Long> result = new LinkedHashMap<>();
                    while (rs.next()) {
                        result.put(rs.getString(1), rs.getLong(2));
                    }
                    return result;
                }, tenantId);
    }

    /** 监控：恢复相关尝试累计（租约释放、超时转待确认、等待重试）。 */
    public Map<String, Long> recoveryAttemptCounts(String tenantId) {
        return jdbc.query("SELECT "
                        + "SUM(CASE WHEN result = 'CANCELED' AND error LIKE '租约过期%' THEN 1 ELSE 0 END), "
                        + "SUM(CASE WHEN result = 'UNKNOWN' THEN 1 ELSE 0 END), "
                        + "SUM(CASE WHEN result = 'RETRY_WAIT' THEN 1 ELSE 0 END) "
                        + "FROM publish_attempt WHERE tenant_id = ?",
                rs -> {
                    Map<String, Long> result = new LinkedHashMap<>();
                    if (rs.next()) {
                        result.put("expiredLeasesReleased", rs.getLong(1));
                        result.put("timeoutToUnknown", rs.getLong(2));
                        result.put("retryWaits", rs.getLong(3));
                    }
                    return result;
                }, tenantId);
    }

    /** 通用单值查询，供监控聚合使用。 */
    public Long jdbcLong(String sql, Object... args) {
        return jdbc.queryForObject(sql, Long.class, args);
    }

    Optional<ClaimedItem> findClaimedForReplay(String tenantId, String itemId, String channel, String businessKey) {
        return jdbc.query("SELECT i.id, i.tenant_id, i.project_id, i.plan_id, i.draft_id, i.draft_revision_id, "
                        + "i.draft_version, i.channel_account_id, i.content_type, i.scheduled_at, i.attempts, i.lease_epoch "
                        + "FROM publish_item i JOIN channel_account a ON a.id = i.channel_account_id "
                        + "AND a.tenant_id = i.tenant_id AND a.project_id = i.project_id "
                        + "WHERE i.tenant_id = ? AND i.id = ? AND a.channel = ? AND i.external_business_key = ? "
                        + "AND i.status IN ('DISPATCHING', 'SUBMITTED', 'UNKNOWN')",
                (rs, rowNum) -> new ClaimedItem(rs.getString(1), rs.getString(2), rs.getString(3),
                        rs.getString(4), rs.getString(5), rs.getString(6), rs.getInt(7), rs.getString(8),
                        rs.getString(9), rs.getTimestamp(10).toInstant(), rs.getInt(11), rs.getInt(12)),
                tenantId, itemId, channel, businessKey).stream().findFirst();
    }

    public String currentStatus(String itemId) {
        return jdbc.queryForObject("SELECT status FROM publish_item WHERE id = ?", String.class, itemId);
    }

    void lockItem(String itemId) {
        jdbc.queryForList("SELECT id FROM publish_item WHERE id = ? FOR UPDATE", String.class, itemId);
    }

    public int cancelPending(PublishPlan plan, Instant now) {
        boolean manual = "MANUAL".equals(plan.mode());
        String sql = "UPDATE publish_item SET status = 'CANCELED', last_error = '计划已停止', "
                + "finished_at = ?, updated_at = ?, lease_owner = NULL, lease_expires_at = NULL, retry_after = NULL "
                + "WHERE plan_id = ?";
        if (manual) {
            Instant cutoff = "PAUSED".equals(plan.status()) ? plan.updatedAt() : now;
            return jdbc.update(sql + " AND status = 'PENDING' AND scheduled_at > ?", Timestamp.from(now), Timestamp.from(now),
                    plan.id(), Timestamp.from(cutoff));
        }
        int canceled = jdbc.update(sql + " AND status IN ('PENDING', 'LEASED', 'RETRY_WAIT')",
                Timestamp.from(now), Timestamp.from(now), plan.id());
        jdbc.update("UPDATE publish_attempt a JOIN publish_item i ON i.id = a.item_id "
                        + "SET a.result = 'CANCELED', a.error = '计划已停止', a.finished_at = ? "
                        + "WHERE i.plan_id = ? AND i.status = 'CANCELED' "
                        + "AND a.lease_epoch = i.lease_epoch AND a.result = 'LEASED'",
                Timestamp.from(now), plan.id());
        return canceled;
    }

    public void markFinished(String itemId, String status, String lastError, Instant now) {
        markFinished(itemId, status, lastError, null, now);
    }

    void markFinished(String itemId, String status, String lastError, Instant publishedAt, Instant now) {
        jdbc.update("UPDATE publish_item SET status = ?, last_error = ?, published_at = ?, finished_at = ?, "
                        + "lease_owner = NULL, lease_expires_at = NULL, retry_after = NULL, updated_at = ? WHERE id = ?",
                status, lastError, publishedAt == null ? null : Timestamp.from(publishedAt), Timestamp.from(now),
                Timestamp.from(now), itemId);
    }

    public void setAttempts(String itemId, int attempts) {
        jdbc.update("UPDATE publish_item SET attempts = ?, updated_at = ? WHERE id = ?",
                attempts, Timestamp.from(Instant.now()), itemId);
    }

    public void requeue(String itemId) {
        jdbc.update("UPDATE publish_item SET status = 'PENDING', last_error = NULL, finished_at = NULL, "
                        + "lease_owner = NULL, lease_expires_at = NULL, retry_after = NULL, updated_at = ? "
                        + "WHERE id = ?",
                Timestamp.from(Instant.now()), itemId);
    }

    public void insertAttempt(AttemptInput input) {
        jdbc.update("INSERT INTO publish_attempt (id, item_id, tenant_id, project_id, attempt_no, result, "
                        + "external_id, receipt_url, receipt_note, error, event_id, channel, lease_epoch, "
                        + "started_at, finished_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                input.id(), input.itemId(), input.tenantId(), input.projectId(), input.attemptNo(), input.result(),
                input.externalId(), input.receiptUrl(), input.receiptNote(), input.error(), input.eventId(),
                input.channel(), input.leaseEpoch(),
                Timestamp.from(input.startedAt()),
                input.finishedAt() == null ? null : Timestamp.from(input.finishedAt()));
    }

    public Optional<AttemptRow> findAttemptByEvent(String itemId, String eventId) {
        if (eventId == null || eventId.isBlank()) {
            return Optional.empty();
        }
        return jdbc.query("SELECT attempt_no, result, external_id, receipt_url, receipt_note, error, event_id, "
                        + "channel, lease_epoch, started_at, finished_at FROM publish_attempt "
                        + "WHERE item_id = ? AND event_id = ?",
                attemptMapper(), itemId, eventId).stream().findFirst();
    }

    public int nextAttemptNo(String itemId) {
        Integer max = jdbc.queryForObject("SELECT COALESCE(MAX(attempt_no), 0) FROM publish_attempt WHERE item_id = ?",
                Integer.class, itemId);
        return (max == null ? 0 : max) + 1;
    }

    public List<AttemptRow> listAttempts(String itemId) {
        return jdbc.query("SELECT attempt_no, result, external_id, receipt_url, receipt_note, error, event_id, "
                        + "channel, lease_epoch, started_at, finished_at FROM publish_attempt WHERE item_id = ? "
                        + "ORDER BY attempt_no DESC",
                attemptMapper(), itemId);
    }

    private org.springframework.jdbc.core.RowMapper<AttemptRow> attemptMapper() {
        return (rs, rowNum) -> new AttemptRow(rs.getInt(1), rs.getString(2), rs.getString(3), rs.getString(4),
                rs.getString(5), rs.getString(6), rs.getString(7), rs.getString(8),
                rs.getObject(9, Integer.class),
                rs.getTimestamp(10).toInstant(),
                rs.getTimestamp(11) == null ? null : rs.getTimestamp(11).toInstant());
    }

    public void insertEvidence(EvidenceRow row) {
        jdbc.update("INSERT INTO publish_evidence (id, tenant_id, project_id, item_id, kind, keyword, channel, region, "
                        + "captured_at, source, note, object_key, created_by, created_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                row.id(), row.tenantId(), row.projectId(), row.itemId(), row.kind(), row.keyword(), row.channel(),
                row.region(), row.capturedAt() == null ? null : Timestamp.from(row.capturedAt()), row.source(),
                row.note(), row.objectKey(), row.createdBy(), Timestamp.from(row.createdAt()));
    }

    public List<EvidenceRow> listEvidence(String itemId) {
        return jdbc.query("SELECT id, tenant_id, project_id, item_id, kind, keyword, channel, region, captured_at, "
                        + "source, note, object_key, created_by, created_at FROM publish_evidence "
                        + "WHERE item_id = ? ORDER BY created_at",
                evidenceMapper(), itemId);
    }

    public Optional<EvidenceRow> findEvidence(String id) {
        return jdbc.query("SELECT id, tenant_id, project_id, item_id, kind, keyword, channel, region, captured_at, "
                        + "source, note, object_key, created_by, created_at FROM publish_evidence WHERE id = ?",
                evidenceMapper(), id).stream().findFirst();
    }

    public int deleteEvidence(String id) {
        return jdbc.update("DELETE FROM publish_evidence WHERE id = ?", id);
    }

    public int countSearchEvidence(String tenantId, String projectId) {
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM publish_evidence WHERE tenant_id = ? "
                + "AND project_id = ? AND kind = 'SEARCH'", Integer.class, tenantId, projectId);
        return count == null ? 0 : count;
    }

    private org.springframework.jdbc.core.RowMapper<EvidenceRow> evidenceMapper() {
        return (rs, rowNum) -> new EvidenceRow(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                rs.getString(5), rs.getString(6), rs.getString(7), rs.getString(8),
                rs.getTimestamp(9) == null ? null : rs.getTimestamp(9).toInstant(), rs.getString(10),
                rs.getString(11), rs.getString(12), rs.getString(13), rs.getTimestamp(14).toInstant());
    }

    public int[] planCounts(String planId) {
        Integer open = jdbc.queryForObject("SELECT COUNT(*) FROM publish_item WHERE plan_id = ? "
                + "AND status IN ('PENDING', 'RUNNING', 'LEASED', 'DISPATCHING', 'SUBMITTED', 'UNKNOWN', "
                + "'BLOCKED', 'RETRY_WAIT', 'MANUAL_REQUIRED')", Integer.class, planId);
        Integer running = jdbc.queryForObject("SELECT COUNT(*) FROM publish_item WHERE plan_id = ? "
                + "AND status IN ('RUNNING', 'LEASED', 'DISPATCHING')", Integer.class, planId);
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
                + "i.scheduled_local, " + RECORD_STATUS + ", i.attempts, i.last_error, i.finished_at, i.published_at, "
                + "(SELECT pa.receipt_url FROM publish_attempt pa WHERE pa.item_id = i.id "
                + "ORDER BY pa.attempt_no DESC LIMIT 1), "
                + "(SELECT pa.external_id FROM publish_attempt pa WHERE pa.item_id = i.id "
                + "ORDER BY pa.attempt_no DESC LIMIT 1), p.purpose, "
                + "(SELECT COUNT(*) FROM publish_evidence e WHERE e.item_id = i.id AND e.kind = 'SEARCH')"
                + RECORD_FROM;
    }

    private org.springframework.jdbc.core.RowMapper<ItemDetail> detailMapper() {
        return (rs, rowNum) -> new ItemDetail(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                rs.getString(5), rs.getString(6), rs.getInt(7), rs.getString(8), rs.getString(9), rs.getString(10),
                rs.getString(11), rs.getTimestamp(12).toInstant(),
                rs.getTimestamp(13).toLocalDateTime().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")),
                rs.getString(14), rs.getInt(15), rs.getString(16),
                rs.getTimestamp(17) == null ? null : rs.getTimestamp(17).toInstant(),
                rs.getTimestamp(18) == null ? null : rs.getTimestamp(18).toInstant(),
                rs.getString(19), rs.getString(20), rs.getString(21), rs.getInt(22));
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

    private static String crop(String error) {
        if (error == null) {
            return null;
        }
        return error.length() > 500 ? error.substring(0, 500) : error;
    }
}
