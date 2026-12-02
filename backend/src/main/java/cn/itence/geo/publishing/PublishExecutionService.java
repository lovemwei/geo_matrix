package cn.itence.geo.publishing;

import java.io.InputStream;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import cn.itence.geo.channel.ChannelAccount;
import cn.itence.geo.channel.ChannelRepository;
import cn.itence.geo.common.audit.AuditRecorder;
import cn.itence.geo.common.auth.AuthenticatedOperator;
import cn.itence.geo.common.error.BusinessException;
import cn.itence.geo.common.error.ErrorCode;
import cn.itence.geo.content.ContentRepository;
import cn.itence.geo.media.MediaStorage;
import cn.itence.geo.project.ProjectAccessGuard;

/**
 * 发布执行：认领、发送许可、投递、回执归并、恢复与对账；人工交付通道由运营回执。
 * 第三方投递在事务外执行：先在短事务里校验并发放发送许可，投递后再在短事务里归并结果。
 */
@Component
public class PublishExecutionService {

    private final PreviewRepository items;
    private final PublishPlanRepository plans;
    private final ChannelRepository channels;
    private final ContentRepository contents;
    private final PublishGateway gateway;
    private final ProjectAccessGuard guard;
    private final AuditRecorder audit;
    private final MediaStorage storage;
    private final TransactionTemplate tx;

    @Value("${geo.publish.lease-ttl-seconds:120}")
    private long leaseTtlSeconds;

    @Value("${geo.publish.max-attempts:3}")
    private int maxAttempts;

    @Value("${geo.publish.retry-backoff-seconds:300}")
    private long retryBackoffSeconds;

    public PublishExecutionService(PreviewRepository items, PublishPlanRepository plans, ChannelRepository channels,
                                   ContentRepository contents, PublishGateway gateway, ProjectAccessGuard guard,
                                   AuditRecorder audit, MediaStorage storage,
                                   PlatformTransactionManager transactionManager) {
        this.items = items;
        this.plans = plans;
        this.channels = channels;
        this.contents = contents;
        this.gateway = gateway;
        this.guard = guard;
        this.audit = audit;
        this.storage = storage;
        this.tx = new TransactionTemplate(transactionManager);
        this.tx.setIsolationLevel(Isolation.READ_COMMITTED.value());
    }

    public record ReceiptCommand(String result, String receiptUrl, String note, String externalId, Instant publishedAt) {
    }

    public record EvidenceInput(String kind, String keyword, String channel, String region, Instant capturedAt,
                                String source, String note, byte[] screenshot, String contentType) {
    }

    public record EvidenceView(String id, String kind, String keyword, String channel, String region,
                               Instant capturedAt, String source, String note, String objectKey, Instant createdAt) {
    }

    public record EvidenceDownload(InputStream stream, String filename) {
    }

    public record RecordView(PreviewRepository.ItemDetail detail, List<PreviewRepository.AttemptRow> attempts) {
    }

    enum PlanAction {
        PAUSE, RESUME, STOP
    }

    public record PlanActionResult(String id, String status, int canceledItems) {
    }

    private record Dispatch(PublishGateway.DeliveryRequest request, PreviewRepository.ClaimedItem item,
                            String businessKey) {
    }

    // ------------------------------------------------------------------ 计划控制

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public PlanActionResult changePlan(AuthenticatedOperator operator, String planId, PlanAction action) {
        PublishPlan current = plans.findById(planId).filter(p -> p.tenantId().equals(operator.tenantId()))
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null));
        guard.requireReviewer(operator, current.projectId());
        plans.lockById(planId);
        PublishPlan plan = plans.findById(planId).orElseThrow();
        String old = plan.status();
        String next;
        int canceled = 0;
        Instant now = Instant.now();
        switch (action) {
            case PAUSE -> {
                if (!List.of("SCHEDULED", "ACTIVE", "PAUSED").contains(old)) {
                    throw new BusinessException(ErrorCode.CONFLICT, "当前计划不能暂停");
                }
                next = "PAUSED";
            }
            case RESUME -> {
                if (!"PAUSED".equals(old)) {
                    throw new BusinessException(ErrorCode.CONFLICT, "只有已暂停的计划可以恢复");
                }
                next = executionStatus(planId);
            }
            case STOP -> {
                if (!List.of("READY", "SCHEDULED", "ACTIVE", "PAUSED", "STOPPED").contains(old)) {
                    throw new BusinessException(ErrorCode.CONFLICT, "当前计划不能停止");
                }
                next = "STOPPED";
                if (!next.equals(old)) {
                    canceled = items.cancelPending(plan, now);
                }
            }
            default -> throw new IllegalStateException("Unexpected plan action " + action);
        }
        if (!old.equals(next)) {
            plans.updateStatus(planId, next, now);
            audit.record(new AuditRecorder.AuditEntry(operator.tenantId(), operator.memberId(),
                    "plan." + action.name().toLowerCase(Locale.ROOT), "publish_plan", planId, null,
                    Map.of("fromStatus", old, "status", next, "canceledItems", canceled)));
        }
        return new PlanActionResult(planId, next, canceled);
    }

    // ------------------------------------------------------------------ 认领与执行

    /** 认领一批到点发布项并写入租约；调用方负责逐条执行。 */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<PreviewRepository.ClaimedItem> claimBatch(int limit) {
        return items.claimDue(limit, Instant.now(), Duration.ofSeconds(leaseTtlSeconds), "worker");
    }

    /** 单条执行：短事务发放发送许可 → 事务外投递 → 短事务归并结果。 */
    public void execute(PreviewRepository.ClaimedItem item) {
        Dispatch dispatch = tx.execute(status -> prepareAndBegin(item));
        if (dispatch == null) {
            return;
        }
        PublishGateway.DeliveryResult result = deliverSafely(dispatch.request());
        tx.execute((org.springframework.transaction.support.TransactionCallback<Void>) status -> {
            plans.lockById(item.planId());
            applyResult(dispatch.item(), dispatch.businessKey() + "-" + UUID.randomUUID(), result, true);
            return null;
        });
    }

    private PublishGateway.DeliveryResult deliverSafely(PublishGateway.DeliveryRequest request) {
        try {
            return gateway.deliver(request);
        } catch (RuntimeException ex) {
            return PublishGateway.DeliveryResult.unknown("投递异常: " + ex.getMessage());
        }
    }

    private Dispatch prepareAndBegin(PreviewRepository.ClaimedItem item) {
        plans.lockById(item.planId());
        PublishPlan plan = plans.findById(item.planId()).orElseThrow();
        if (!items.lockClaim(item, Instant.now())) {
            return null;
        }
        if (!List.of("SCHEDULED", "ACTIVE").contains(plan.status())) {
            String note = "STOPPED".equals(plan.status()) ? "计划已停止，未投递" : "计划未处于执行状态，未投递";
            Instant now = Instant.now();
            items.updateAttemptOutcome(item.id(), item.leaseEpoch(), "CANCELED", null, null, null, note, null, now, now);
            if ("STOPPED".equals(plan.status())) {
                items.markFinished(item.id(), "CANCELED", note, now);
            } else {
                items.requeue(item.id());
            }
            return null;
        }
        ChannelAccount account = channels.lockAccount(item.tenantId(), item.projectId(), item.channelAccountId())
                .orElse(null);
        ContentRepository.ContentRevisionRow revision = contents
                .findRevision(item.tenantId(), item.projectId(), item.draftRevisionId()).orElse(null);
        if (account == null || revision == null) {
            String error = account == null ? "账号不存在" : "稿件版本不存在";
            failWithoutPermission(item, error);
            return null;
        }
        if (!"ACTIVE".equals(account.status()) || !"ACTIVE".equals(account.authStatus()) || !account.publishEnabled()) {
            failWithoutPermission(item, "账号已停用或授权不可用");
            return null;
        }
        String businessKey = "geo-" + item.id() + "-" + item.leaseEpoch();
        boolean began = items.beginDispatch(item.id(), item.leaseEpoch(), businessKey, Instant.now(),
                Duration.ofSeconds(leaseTtlSeconds));
        if (!began) {
            return null;
        }
        var request = new PublishGateway.DeliveryRequest(item.id(), account.id(), account.channel(),
                account.accountIdentifier(), item.contentType(), revision.title(), revision.description(), businessKey);
        return new Dispatch(request, item, businessKey);
    }

    /** 未取得发送许可的失败：直接记失败，不进入待确认。 */
    private void failWithoutPermission(PreviewRepository.ClaimedItem item, String error) {
        Instant now = Instant.now();
        items.updateAttemptOutcome(item.id(), item.leaseEpoch(), "FAILED", null, null, null, error, null, now, now);
        items.markFinished(item.id(), "FAILED", crop(error), now);
        refreshPlan(item.planId());
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void applyCallback(String tenantId, String itemId, String channel, String businessKey, String eventId,
                              PublishGateway.DeliveryResult result) {
        items.findClaimedForReplay(tenantId, itemId, channel, businessKey).ifPresent(item -> {
            plans.lockById(item.planId());
            applyResult(item, eventId, result, false);
        });
    }

    private void applyResult(PreviewRepository.ClaimedItem item, String eventId, PublishGateway.DeliveryResult result,
                             boolean allowRetry) {
        Instant now = Instant.now();
        boolean applied = switch (result.outcome()) {
            case DELIVERED -> items.reportSuccess(item, eventId, result.externalId(), result.receiptUrl(),
                    result.receiptNote(), result.publishedAt(), now);
            case REJECTED -> {
                boolean stopped = plans.findById(item.planId()).filter(p -> "STOPPED".equals(p.status())).isPresent();
                Instant retryAfter = allowRetry && !stopped && item.attempts() < maxAttempts
                        ? now.plusSeconds(retryBackoffSeconds) : null;
                yield items.reportFailure(item, eventId, result.error(), now, retryAfter);
            }
            case UNKNOWN -> items.reportUnknown(item, eventId, result.error(), now);
        };
        if (applied) {
            refreshPlan(item.planId());
        }
    }

    // ------------------------------------------------------------------ 恢复

    public record RecoveryCounts(int expiredLeases, int timeoutToUnknown, int retryRequeued) {
    }

    /** 恢复扫描：释放无发送许可的过期租约，把超时未归的发送项转待确认，到点等待重试项重新排队。 */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public RecoveryCounts recoverExpiredDetailed(String tenantId) {
        Instant now = Instant.now();
        int leases = releaseExpiredLeases(tenantId, now);
        int expiredUnknown = items.expireUnknown(tenantId, now, Duration.ofSeconds(leaseTtlSeconds));
        int requeued = items.expireRetry(tenantId, now);
        return new RecoveryCounts(leases, expiredUnknown, requeued);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public int recoverExpired() {
        RecoveryCounts counts = recoverExpiredDetailed(null);
        return counts.expiredLeases() + counts.timeoutToUnknown() + counts.retryRequeued();
    }

    /** 释放无发送许可的过期租约（供恢复任务与测试调用）。 */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public int releaseExpiredLeases() {
        return releaseExpiredLeases(null, Instant.now());
    }

    private int releaseExpiredLeases(String tenantId, Instant now) {
        List<Object[]> rows = items.findExpiredLeases(tenantId, now);
        int released = 0;
        for (Object[] row : rows) {
            String planId = (String) row[2];
            plans.lockById(planId);
            boolean stopped = plans.findById(planId).filter(p -> "STOPPED".equals(p.status())).isPresent();
            if (items.releaseExpiredLease((String) row[0], (Integer) row[1], stopped, now)) {
                refreshPlan(planId);
                released++;
            }
        }
        return released;
    }

    // ------------------------------------------------------------------ 人工回执

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public RecordView receipt(AuthenticatedOperator operator, String itemId, ReceiptCommand command) {
        RecordView view = applyReceipt(operator, itemId, command);
        audit.record(new AuditRecorder.AuditEntry(operator.tenantId(), operator.memberId(), "publish.receipt",
                "publish_item", itemId, null, Map.of("result", view.detail().status())));
        return view;
    }

    /** 批量人工回执：同一事务内串行处理，逐条校验并记录审计。 */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<RecordView> batchReceipt(AuthenticatedOperator operator, List<String> itemIds, ReceiptCommand command) {
        List<RecordView> results = new ArrayList<>();
        for (String itemId : itemIds) {
            RecordView view = applyReceipt(operator, itemId, command);
            audit.record(new AuditRecorder.AuditEntry(operator.tenantId(), operator.memberId(), "publish.receipt",
                    "publish_item", itemId, null, Map.of("result", view.detail().status())));
            results.add(view);
        }
        return results;
    }

    private RecordView applyReceipt(AuthenticatedOperator operator, String itemId, ReceiptCommand command) {
        PreviewRepository.ItemDetail detail = requireItem(operator, itemId);
        if (!"MANUAL".equals(detail.mode())) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "自动执行通道的发布项不接受人工回执");
        }
        Instant now = Instant.now();
        if (detail.scheduledAt().isAfter(now)) {
            throw new BusinessException(ErrorCode.CONFLICT, "到达计划时点后可登记人工回执");
        }
        if (!List.of("MANUAL_REQUIRED", "RUNNING", "FAILED").contains(detail.status())) {
            throw new BusinessException(ErrorCode.CONFLICT, "发布项当前状态为 " + detail.status());
        }
        String result = normalizeResult(command.result());
        String receiptUrl = validateReceiptUrl(command.receiptUrl());
        String externalId = blankToNull(command.externalId());
        String note = blankToNull(command.note());
        boolean succeeded = "SUCCEEDED".equals(result);
        if (succeeded && externalId == null && receiptUrl == null) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "已发布回执须填写作品 ID 或凭证链接");
        }
        if (!succeeded && note == null) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "未发布回执须填写原因");
        }
        if (succeeded && "FAILED".equals(detail.status())) {
            requireAvailableQuota(operator.tenantId(), detail);
        }
        String error = succeeded ? null : note;
        int attemptNo = items.nextAttemptNo(itemId);
        items.insertAttempt(new PreviewRepository.AttemptInput(UUID.randomUUID().toString(), itemId,
                operator.tenantId(), projectIdOf(detail), attemptNo, result, externalId, receiptUrl, note, error,
                null, null, null, now, now));
        items.setAttempts(itemId, attemptNo);
        items.markFinished(itemId, result, crop(error), succeeded ? command.publishedAt() : null, now);
        refreshPlan(detail.planId());
        return new RecordView(items.findItemDetail(itemId), items.listAttempts(itemId));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public RecordView retry(AuthenticatedOperator operator, String itemId) {
        PreviewRepository.ItemDetail detail = requireItem(operator, itemId);
        if (plans.findById(detail.planId()).filter(p -> "STOPPED".equals(p.status())).isPresent()) {
            throw new BusinessException(ErrorCode.CONFLICT, "计划已停止");
        }
        if (!List.of("FAILED", "RETRY_WAIT").contains(detail.status())) {
            throw new BusinessException(ErrorCode.CONFLICT, "只有失败或等待重试的发布项可以重试");
        }
        if ("FAILED".equals(detail.status())) {
            requireAvailableQuota(operator.tenantId(), detail);
        }
        items.requeue(itemId);
        refreshPlan(detail.planId());
        audit.record(new AuditRecorder.AuditEntry(operator.tenantId(), operator.memberId(), "publish.retried",
                "publish_item", itemId, null, Map.of()));
        return new RecordView(items.findItemDetail(itemId), items.listAttempts(itemId));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public RecordView skip(AuthenticatedOperator operator, String itemId) {
        PreviewRepository.ItemDetail detail = requireItem(operator, itemId);
        if (!List.of("PENDING", "MANUAL_REQUIRED", "FAILED", "RETRY_WAIT").contains(detail.status())) {
            throw new BusinessException(ErrorCode.CONFLICT, "当前状态不可跳过: " + detail.status());
        }
        items.markFinished(itemId, "SKIPPED", "人工跳过", Instant.now());
        refreshPlan(detail.planId());
        audit.record(new AuditRecorder.AuditEntry(operator.tenantId(), operator.memberId(), "publish.skipped",
                "publish_item", itemId, null, Map.of()));
        return new RecordView(items.findItemDetail(itemId), items.listAttempts(itemId));
    }

    /** 对账：把待确认项核为已发布或明确未发布，附理由与证据。 */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public RecordView reconcile(AuthenticatedOperator operator, String itemId, String conclusion, String reason,
                                String externalId, String receiptUrl, Instant publishedAt) {
        PreviewRepository.ItemDetail detail = findItem(itemId);
        guard.requireReviewer(operator, projectIdOf(detail));
        plans.lockById(detail.planId());
        items.lockItem(itemId);
        detail = findItem(itemId);
        if (!"UNKNOWN".equals(detail.status())) {
            throw new BusinessException(ErrorCode.CONFLICT, "只有待确认的发布项需要对账，当前状态 " + detail.status());
        }
        String normalized = normalizeConclusion(conclusion);
        Instant now = Instant.now();
        String workId = blankToNull(externalId);
        String url = validateReceiptUrl(receiptUrl);
        if (blankToNull(reason) == null || ("SUCCEEDED".equals(normalized) && workId == null && url == null)) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "对账须填写原因，已发布还须提供作品 ID 或凭证链接");
        }
        items.reconcile(itemId, "reconcile-" + UUID.randomUUID(), normalized, workId, url, reason, publishedAt, now);
        refreshPlan(detail.planId());
        audit.record(new AuditRecorder.AuditEntry(operator.tenantId(), operator.memberId(), "publish.reconciled",
                "publish_item", itemId, null, Map.of("conclusion", normalized, "reason", reason == null ? "" : reason)));
        return new RecordView(items.findItemDetail(itemId), items.listAttempts(itemId));
    }

    // ------------------------------------------------------------------ 凭证

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public EvidenceView addEvidence(AuthenticatedOperator operator, String itemId, EvidenceInput input) {
        PreviewRepository.ItemDetail detail = requireItem(operator, itemId);
        String kind = normalizeEvidenceKind(input.kind());
        Instant capturedAt = input.capturedAt() == null ? Instant.now() : input.capturedAt();
        Instant now = Instant.now();
        String evidenceId = UUID.randomUUID().toString();
        String objectKey = null;
        String projectId = items.findItemProject(itemId);
        if (input.screenshot() != null && input.screenshot().length > 0) {
            String extension = extensionOf(input.contentType());
            objectKey = "projects/" + projectId + "/evidence/" + itemId + "/" + evidenceId + extension;
            storage.put(objectKey, input.contentType() == null ? "image/png" : input.contentType(),
                    input.screenshot().length, new java.io.ByteArrayInputStream(input.screenshot()));
        }
        PreviewRepository.EvidenceRow row = new PreviewRepository.EvidenceRow(evidenceId, operator.tenantId(),
                projectId, itemId, kind, blankToNull(input.keyword()), blankToNull(input.channel()),
                blankToNull(input.region()), capturedAt, normalizeSource(input.source()), blankToNull(input.note()),
                objectKey, operator.memberId(), now);
        items.insertEvidence(row);
        audit.record(new AuditRecorder.AuditEntry(operator.tenantId(), operator.memberId(), "publish.evidence.added",
                "publish_item", itemId, null, Map.of("kind", kind, "objectKey", objectKey == null ? "" : objectKey)));
        return toEvidenceView(row);
    }

    @Transactional(readOnly = true)
    public List<EvidenceView> listEvidence(AuthenticatedOperator operator, String itemId) {
        PreviewRepository.ItemDetail detail = findItem(itemId);
        guard.requireViewable(operator, projectIdOf(detail));
        return items.listEvidence(itemId).stream().map(this::toEvidenceView).toList();
    }

    @Transactional(readOnly = true)
    public EvidenceDownload evidenceDownload(AuthenticatedOperator operator, String evidenceId) {
        var row = items.findEvidence(evidenceId).filter(evidence -> evidence.objectKey() != null)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null));
        guard.requireViewable(operator, row.projectId());
        String key = row.objectKey();
        return new EvidenceDownload(storage.openStream(key), key.substring(key.lastIndexOf('/') + 1));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void deleteEvidence(AuthenticatedOperator operator, String evidenceId) {
        var row = items.findEvidence(evidenceId)
                .filter(r -> {
                    requireItem(operator, r.itemId());
                    return true;
                })
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null));
        if (row.objectKey() != null) {
            storage.delete(row.objectKey());
        }
        items.deleteEvidence(evidenceId);
    }

    // ------------------------------------------------------------------ 辅助

    private EvidenceView toEvidenceView(PreviewRepository.EvidenceRow row) {
        return new EvidenceView(row.id(), row.kind(), row.keyword(), row.channel(), row.region(), row.capturedAt(),
                row.source(), row.note(), row.objectKey(), row.createdAt());
    }

    private void requireAvailableQuota(String tenantId, PreviewRepository.ItemDetail detail) {
        ChannelAccount account = channels.lockAccount(tenantId, projectIdOf(detail), detail.accountId())
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null));
        ZoneId zone = ZoneId.of(channels.tenantTimezone(tenantId));
        var date = detail.scheduledAt().atZone(zone).toLocalDate();
        int reserved = channels.reservedCount(account, date.atStartOfDay(zone).toInstant(),
                date.plusDays(1).atStartOfDay(zone).toInstant());
        if (reserved >= account.dailyLimit()) {
            throw new BusinessException(ErrorCode.PUBLISH_QUOTA_INSUFFICIENT, null);
        }
    }

    /** 计划状态回算：还有未结束项→进行中/待执行，全部结束→已完成。 */
    void refreshPlan(String planId) {
        plans.updateExecutionStatus(planId, executionStatus(planId));
    }

    private String executionStatus(String planId) {
        int[] counts = items.planCounts(planId);
        int open = counts[0];
        int running = counts[1];
        int total = counts[2];
        return open > 0 ? (running > 0 ? "ACTIVE" : "SCHEDULED")
                : (total > 0 ? "COMPLETED" : "SCHEDULED");
    }

    private PreviewRepository.ItemDetail requireItem(AuthenticatedOperator operator, String itemId) {
        PreviewRepository.ItemDetail detail = findItem(itemId);
        guard.requirePlanEditor(operator, projectIdOf(detail));
        plans.lockById(detail.planId());
        items.lockItem(itemId);
        return findItem(itemId);
    }

    private PreviewRepository.ItemDetail findItem(String itemId) {
        PreviewRepository.ItemDetail detail = items.findItemDetail(itemId);
        if (detail == null) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null);
        }
        return detail;
    }

    private String projectIdOf(PreviewRepository.ItemDetail detail) {
        return items.findItemProject(detail.id());
    }

    private String normalizeResult(String result) {
        if (result == null || result.isBlank()) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "回执结果不能为空");
        }
        String normalized = result.trim().toUpperCase(Locale.ROOT);
        if (!List.of("SUCCEEDED", "FAILED").contains(normalized)) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "回执结果取值不受支持: " + result);
        }
        return normalized;
    }

    private String normalizeConclusion(String conclusion) {
        if (conclusion == null || conclusion.isBlank()) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "对账结论不能为空");
        }
        String normalized = conclusion.trim().toUpperCase(Locale.ROOT);
        if (!List.of("SUCCEEDED", "FAILED").contains(normalized)) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "对账结论取值不受支持: " + conclusion);
        }
        return normalized;
    }

    private String normalizeEvidenceKind(String kind) {
        String normalized = kind == null ? "" : kind.trim().toUpperCase(Locale.ROOT);
        if (!List.of("SEARCH", "PUBLISH_RECEIPT").contains(normalized)) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "凭证类型取值不受支持: " + kind);
        }
        return normalized;
    }

    private String normalizeSource(String source) {
        String normalized = source == null ? "MANUAL" : source.trim().toUpperCase(Locale.ROOT);
        if (!List.of("MANUAL", "PLATFORM").contains(normalized)) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "凭证来源取值不受支持: " + source);
        }
        return normalized;
    }

    private String validateReceiptUrl(String rawUrl) {
        String value = blankToNull(rawUrl);
        if (value == null) {
            return null;
        }
        try {
            URI uri = URI.create(value);
            if (uri.getHost() != null && uri.getUserInfo() == null
                    && ("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))) {
                return value;
            }
        } catch (IllegalArgumentException ignored) {
        }
        throw new BusinessException(ErrorCode.VALIDATION_FAILED, "凭证链接须为有效的 HTTP 或 HTTPS 地址");
    }

    private static String extensionOf(String contentType) {
        if (contentType == null) {
            return ".png";
        }
        return switch (contentType) {
            case "image/jpeg", "image/jpg" -> ".jpg";
            case "image/webp" -> ".webp";
            case "image/gif" -> ".gif";
            default -> ".png";
        };
    }

    private String crop(String error) {
        if (error == null) {
            return null;
        }
        return error.length() > 500 ? error.substring(0, 500) : error;
    }

    private String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
