package cn.itence.geo.publishing;

import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import cn.itence.geo.channel.ChannelAccount;
import cn.itence.geo.channel.ChannelRepository;
import cn.itence.geo.common.audit.AuditRecorder;
import cn.itence.geo.common.auth.AuthenticatedOperator;
import cn.itence.geo.common.error.BusinessException;
import cn.itence.geo.common.error.ErrorCode;
import cn.itence.geo.content.ContentRepository;
import cn.itence.geo.project.ProjectAccessGuard;

/**
 * 发布执行：Worker 认领到点发布项并通过通道投递；人工交付通道由运营回执。
 * 每次执行写一条 attempt，发布项进入终态后回算计划状态（ACTIVE / COMPLETED）。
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

    public PublishExecutionService(PreviewRepository items, PublishPlanRepository plans, ChannelRepository channels,
                                   ContentRepository contents, PublishGateway gateway, ProjectAccessGuard guard,
                                   AuditRecorder audit) {
        this.items = items;
        this.plans = plans;
        this.channels = channels;
        this.contents = contents;
        this.gateway = gateway;
        this.guard = guard;
        this.audit = audit;
    }

    public record ReceiptCommand(String result, String receiptUrl, String note, String externalId) {
    }

    public record RecordView(PreviewRepository.ItemDetail detail, List<PreviewRepository.AttemptRow> attempts) {
    }

    enum PlanAction {
        PAUSE, RESUME, STOP
    }

    public record PlanActionResult(String id, String status, int canceledItems) {
    }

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

    /** 认领一批到点发布项；调用方负责逐条执行。 */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<PreviewRepository.ClaimedItem> claimBatch(int limit) {
        List<PreviewRepository.ClaimedItem> claimed = items.claimDue(limit, Instant.now());
        Instant now = Instant.now();
        claimed.forEach(item -> items.markRunning(item.id(), now));
        return claimed;
    }

    /** 单条执行：投递 → 写尝试 → 终态 → 回算计划。 */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void execute(PreviewRepository.ClaimedItem item) {
        Instant startedAt = Instant.now();
        plans.lockById(item.planId());
        PublishPlan plan = plans.findById(item.planId()).orElseThrow();
        if (!items.lockClaim(item)) {
            return;
        }
        if (!List.of("SCHEDULED", "ACTIVE").contains(plan.status())) {
            String note = "STOPPED".equals(plan.status()) ? "计划已停止，未投递" : "计划未处于执行状态，未投递";
            items.insertAttempt(UUID.randomUUID().toString(), item.id(), item.tenantId(), item.projectId(),
                    item.attempts() + 1, "CANCELED", null, null, note, null, startedAt, Instant.now());
            if ("STOPPED".equals(plan.status())) {
                items.markFinished(item.id(), "CANCELED", note, Instant.now());
            } else {
                items.requeue(item.id());
            }
            return;
        }
        ChannelAccount account = channels.findAccount(item.channelAccountId()).orElse(null);
        ContentRepository.ContentRevisionRow revision = contents
                .findRevision(item.tenantId(), item.projectId(), item.draftRevisionId()).orElse(null);
        if (account == null || revision == null) {
            String error = account == null ? "账号不存在" : "稿件版本不存在";
            finish(item, startedAt, false, null, null, null, error);
            return;
        }
        if (!"ACTIVE".equals(account.status()) || !"ACTIVE".equals(account.authStatus()) || !account.publishEnabled()) {
            finish(item, startedAt, false, null, null, null, "账号已停用或授权不可用");
            return;
        }
        PublishGateway.DeliveryResult result;
        try {
            result = gateway.deliver(new PublishGateway.DeliveryRequest(item.id(), account.id(), account.channel(),
                    account.accountIdentifier(), item.contentType(), revision.title(), revision.description()));
        } catch (RuntimeException ex) {
            result = PublishGateway.DeliveryResult.failed("投递异常: " + ex.getMessage());
        }
        finish(item, startedAt, result.success(), result.externalId(), result.receiptUrl(), result.receiptNote(),
                result.error());
    }

    private void finish(PreviewRepository.ClaimedItem item, Instant startedAt, boolean success, String externalId,
                        String receiptUrl, String receiptNote, String error) {
        Instant finishedAt = Instant.now();
        String status = success ? "SUCCEEDED" : "FAILED";
        items.insertAttempt(UUID.randomUUID().toString(), item.id(), item.tenantId(), item.projectId(),
                item.attempts() + 1, status, externalId, receiptUrl, receiptNote, error, startedAt, finishedAt);
        items.markFinished(item.id(), status, crop(error), finishedAt);
        refreshPlan(item.planId());
    }

    /** 人工交付回执：仅 MANUAL 计划的发布项可登记，自动执行通道不接受。 */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public RecordView receipt(AuthenticatedOperator operator, String itemId, ReceiptCommand command) {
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
        String error = succeeded ? null : note;
        int attemptNo = items.nextAttemptNo(itemId);
        items.insertAttempt(UUID.randomUUID().toString(), itemId, operator.tenantId(), projectIdOf(detail),
                attemptNo, result, externalId, receiptUrl, note, error, now, now);
        items.setAttempts(itemId, attemptNo);
        items.markFinished(itemId, result, crop(error), now);
        refreshPlan(detail.planId());
        audit.record(new AuditRecorder.AuditEntry(operator.tenantId(), operator.memberId(), "publish.receipt",
                "publish_item", itemId, null, Map.of("result", result, "attemptNo", attemptNo)));
        return new RecordView(items.findItemDetail(itemId), items.listAttempts(itemId));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public RecordView retry(AuthenticatedOperator operator, String itemId) {
        PreviewRepository.ItemDetail detail = requireItem(operator, itemId);
        if (plans.findById(detail.planId()).filter(p -> "STOPPED".equals(p.status())).isPresent()) {
            throw new BusinessException(ErrorCode.CONFLICT, "计划已停止");
        }
        if (!"FAILED".equals(detail.status())) {
            throw new BusinessException(ErrorCode.CONFLICT, "只有失败的发布项可以重试");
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
        if (!List.of("PENDING", "MANUAL_REQUIRED", "FAILED").contains(detail.status())) {
            throw new BusinessException(ErrorCode.CONFLICT, "当前状态不可跳过: " + detail.status());
        }
        items.markFinished(itemId, "SKIPPED", "人工跳过", Instant.now());
        refreshPlan(detail.planId());
        audit.record(new AuditRecorder.AuditEntry(operator.tenantId(), operator.memberId(), "publish.skipped",
                "publish_item", itemId, null, Map.of()));
        return new RecordView(items.findItemDetail(itemId), items.listAttempts(itemId));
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
        PreviewRepository.ItemDetail detail = items.findItemDetail(itemId);
        if (detail == null) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null);
        }
        guard.requirePlanEditor(operator, projectIdOf(detail));
        plans.lockById(detail.planId());
        return items.findItemDetail(itemId);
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
