package cn.itence.geo.publishing;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import cn.itence.geo.channel.ChannelAccount;
import cn.itence.geo.channel.ChannelRepository;
import cn.itence.geo.common.audit.AuditRecorder;
import cn.itence.geo.common.auth.AuthenticatedOperator;
import cn.itence.geo.common.error.BusinessException;
import cn.itence.geo.common.error.ErrorCode;
import cn.itence.geo.project.ClientProject;
import cn.itence.geo.project.ProjectAccessGuard;

/**
 * 终端执行（设计文档 §9.2）：配对、心跳、启动、认领、发送许可与结果回传。
 * 设备凭据只以摘要入库；配对码短时一次性；认领与发送许可复用发布项的租约与尝试。
 */
@Service
public class ExecutorDeviceService {

    /** 设备请求头：与操作者会话令牌完全分开，权限窄到只覆盖本项目已授权账号。 */
    public static final String TOKEN_HEADER = "X-Executor-Token";

    private static final Logger log = LoggerFactory.getLogger(ExecutorDeviceService.class);

    private static final Set<String> OUTCOMES = Set.of("DELIVERED", "REJECTED", "UNKNOWN", "BLOCKED");

    private final ExecutorRepository repo;
    private final ChannelRepository channels;
    private final PublishPlanRepository plans;
    private final PreviewRepository items;
    private final PublishExecutionService execution;
    private final ProjectAccessGuard guard;
    private final AuditRecorder audit;
    private final ObjectMapper objectMapper;

    @Value("${geo.executor.min-version:1.0.0}")
    private String minVersion;

    @Value("${geo.executor.pair-code-ttl-minutes:15}")
    private long pairCodeTtlMinutes;

    @Value("${geo.executor.offline-seconds:90}")
    private long offlineSeconds;

    @Value("${geo.executor.claim-limit:5}")
    private int claimLimit;

    @Value("${geo.executor.lease-seconds:300}")
    private long leaseSeconds;

    public ExecutorDeviceService(ExecutorRepository repo, ChannelRepository channels, PublishPlanRepository plans,
                                 PreviewRepository items, PublishExecutionService execution, ProjectAccessGuard guard,
                                 AuditRecorder audit, ObjectMapper objectMapper) {
        this.repo = repo;
        this.channels = channels;
        this.plans = plans;
        this.items = items;
        this.execution = execution;
        this.guard = guard;
        this.audit = audit;
        this.objectMapper = objectMapper;
    }

    public record PairCodeView(String code, Instant expiresAt, List<String> accountIds) {
    }

    public record PairResult(String deviceId, String token, String projectId, Instant serverTime,
                             List<String> accountIds) {
    }

    public record GrantView(String accountId, String accountName, String accountIdentifier, String channel,
                            String status) {
    }

    public record DeviceView(String id, String name, String platform, String version, String status, boolean online,
                             Instant lastHeartbeatAt, String lastError, Instant createdAt, List<GrantView> grants) {
    }

    public record HeartbeatView(String deviceId, String name, String status, boolean online, Instant serverTime,
                                String minVersion, boolean upgradeRequired) {
    }

    public record TaskView(String itemId, String attemptId, int attemptNo, int leaseEpoch, String planId,
                           String planName, String channelAccountId, String accountName, String accountIdentifier,
                           String channel, String contentType, Instant scheduledAt, String title, String description,
                           Instant leaseExpiresAt) {
    }

    public record BeginView(String attemptId, String businessKey, Instant leaseExpiresAt) {
    }

    public record ExtendView(String attemptId, Instant leaseExpiresAt) {
    }

    public record ReportCommand(String outcome, String externalId, String receiptUrl, String note, Instant publishedAt,
                                String eventId) {
    }

    public record ReportView(String itemId, String status, boolean duplicate) {
    }

    // ------------------------------------------------------------------ 管理端

    /** 为项目和账号范围签发短时一次性配对码；明文只在本次响应返回。 */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public PairCodeView issuePairCode(AuthenticatedOperator operator, String projectId, List<String> accountIds) {
        ClientProject project = guard.requirePlanEditor(operator, projectId);
        List<String> scoped = normalizeAccounts(project, accountIds);
        if (scoped.isEmpty()) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "签发配对码至少选择一个账号");
        }
        String code = ExecutorCodes.newPairCode();
        Instant now = Instant.now();
        Instant expiresAt = now.plus(Duration.ofMinutes(pairCodeTtlMinutes));
        repo.insertPairCode(new ExecutorRepository.PairCodeRow(UUID.randomUUID().toString(), operator.tenantId(),
                project.id(), ExecutorCodes.sha256(ExecutorCodes.normalizePairCode(code)), write(scoped), "PENDING",
                expiresAt, null, null, operator.memberId(), now));
        audit.record(new AuditRecorder.AuditEntry(operator.tenantId(), operator.memberId(), "executor.pair_code.issued",
                "executor_pair_code", null, null, Map.of("projectId", project.id(), "accounts", scoped.size())));
        return new PairCodeView(code, expiresAt, scoped);
    }

    @Transactional(readOnly = true)
    public List<DeviceView> listDevices(AuthenticatedOperator operator, String projectId) {
        ClientProject project = guard.requireViewable(operator, projectId);
        Instant now = Instant.now();
        List<DeviceView> views = new ArrayList<>();
        for (ExecutorRepository.DeviceRow device : repo.listDevices(operator.tenantId(), project.id())) {
            views.add(toView(device, now));
        }
        return views;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public DeviceView updateGrants(AuthenticatedOperator operator, String deviceId, List<String> accountIds) {
        ExecutorRepository.DeviceRow device = requireDeviceRecord(operator, deviceId);
        ClientProject project = guard.requirePlanEditor(operator, device.projectId());
        List<String> scoped = normalizeAccounts(project, accountIds);
        Instant now = Instant.now();
        // 方法本身已在事务里，逐条写授权与撤销多余授权同属一个事务，缩小范围立即生效
        for (String accountId : scoped) {
            repo.upsertGrant(device.id(), operator.tenantId(), device.projectId(), accountId, now);
        }
        repo.revokeMissingGrants(device.id(), scoped, now);
        audit.record(new AuditRecorder.AuditEntry(operator.tenantId(), operator.memberId(), "executor.grants.updated",
                "executor_device", deviceId, null, Map.of("accounts", scoped.size())));
        return toView(repo.findDevice(deviceId).orElseThrow(), now);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public DeviceView revoke(AuthenticatedOperator operator, String deviceId) {
        ExecutorRepository.DeviceRow device = requireDeviceRecord(operator, deviceId);
        guard.requirePlanEditor(operator, device.projectId());
        Instant now = Instant.now();
        repo.revokeDevice(deviceId, now);
        audit.record(new AuditRecorder.AuditEntry(operator.tenantId(), operator.memberId(), "executor.device.revoked",
                "executor_device", deviceId, null, Map.of()));
        return toView(repo.findDevice(deviceId).orElseThrow(), now);
    }

    /** 启动终端计划：READY→ACTIVE 前核对设备在线、版本可用且授权范围覆盖计划账号。 */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public PublishExecutionService.PlanActionResult startTerminalPlan(AuthenticatedOperator operator, String planId,
                                                                    String deviceId) {
        PublishPlan plan = plans.findById(planId).filter(p -> p.tenantId().equals(operator.tenantId()))
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null));
        guard.requirePlanEditor(operator, plan.projectId());
        if (!"TERMINAL".equals(plan.mode())) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "只有终端执行计划需要启动");
        }
        if (List.of("ACTIVE", "SCHEDULED").contains(plan.status())) {
            // 重复启动不新增任务：已启动或已有执行结果的终端计划直接返回当前状态
            return new PublishExecutionService.PlanActionResult(planId, plan.status(), 0);
        }
        if (!"READY".equals(plan.status())) {
            throw new BusinessException(ErrorCode.CONFLICT, "只有待启动的终端计划可以启动，当前状态 " + plan.status());
        }
        ExecutorRepository.DeviceRow device = repo.findDevice(deviceId)
                .filter(d -> d.tenantId().equals(operator.tenantId()) && d.projectId().equals(plan.projectId()))
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null));
        Instant now = Instant.now();
        requireReadyDevice(device, now);
        List<String> planAccounts = repo.planAccountIds(planId);
        Set<String> granted = new LinkedHashSet<>(repo.activeGrantAccountIds(device.id()));
        List<String> missing = planAccounts.stream().filter(id -> !granted.contains(id)).toList();
        if (!missing.isEmpty()) {
            throw new BusinessException(ErrorCode.EXECUTOR_DEVICE_NOT_READY,
                    "设备未获授权计划内的 " + missing.size() + " 个账号");
        }
        plans.updateStatus(planId, "ACTIVE", now);
        audit.record(new AuditRecorder.AuditEntry(operator.tenantId(), operator.memberId(), "plan.started",
                "publish_plan", planId, null, Map.of("mode", "TERMINAL", "deviceId", deviceId)));
        return new PublishExecutionService.PlanActionResult(planId, "ACTIVE", 0);
    }

    // ------------------------------------------------------------------ 设备端

    /** 配对：一次性配对码换设备凭据，同时写入账号授权范围。 */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public PairResult pair(String code, String name, String platform, String version) {
        String normalized = ExecutorCodes.normalizePairCode(code);
        if (normalized.length() != 8) {
            throw new BusinessException(ErrorCode.EXECUTOR_PAIR_CODE_INVALID, null);
        }
        Instant now = Instant.now();
        ExecutorRepository.PairCodeRow row = repo.findPairCodeByHash(ExecutorCodes.sha256(normalized))
                .orElseThrow(() -> new BusinessException(ErrorCode.EXECUTOR_PAIR_CODE_INVALID, null));
        if (!"PENDING".equals(row.status()) || row.consumedAt() != null || !row.expiresAt().isAfter(now)) {
            throw new BusinessException(ErrorCode.EXECUTOR_PAIR_CODE_INVALID, null);
        }
        String deviceName = requireDeviceName(name, platform);
        List<String> accountIds = readAccounts(row.accountIdsJson());
        String deviceId = UUID.randomUUID().toString();
        String token = ExecutorCodes.newDeviceToken();
        String credentialHash = ExecutorCodes.sha256(token);
        int consumed = repo.consumePairCode(row.id(), deviceId, now);
        if (consumed != 1) {
            throw new BusinessException(ErrorCode.EXECUTOR_PAIR_CODE_INVALID, null);
        }
        repo.insertDevice(new ExecutorRepository.DeviceRow(deviceId, row.tenantId(), row.projectId(), deviceName,
                normalizePlatform(platform), ExecutorCodes.sanitizeVersion(version), "ACTIVE", credentialHash, null,
                row.createdBy(), now, null, null), row.id());
        for (String accountId : accountIds) {
            repo.upsertGrant(deviceId, row.tenantId(), row.projectId(), accountId, now);
        }
        audit.record(new AuditRecorder.AuditEntry(row.tenantId(), row.createdBy(), "executor.device.paired",
                "executor_device", deviceId, null, Map.of("projectId", row.projectId(), "accounts", accountIds.size())));
        return new PairResult(deviceId, token, row.projectId(), now, accountIds);
    }

    /** 心跳：上报版本；在线与否由心跳时间判定，版本过低时把原因记到设备的 last_error 供管理端展示。 */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public HeartbeatView heartbeat(String token, String version) {
        ExecutorRepository.DeviceRow device = requireDevice(token);
        Instant now = Instant.now();
        String reported = ExecutorCodes.sanitizeVersion(version);
        repo.touchHeartbeat(device.id(), reported, now);
        String effective = reported == null ? device.version() : reported;
        boolean upgradeRequired = !ExecutorCodes.isAtLeast(effective, minVersion);
        repo.updateDeviceError(device.id(), upgradeRequired
                ? "终端版本 " + (effective == null ? "未上报" : effective) + " 低于最低版本 " + minVersion : null);
        return new HeartbeatView(device.id(), device.name(), device.status(), true, now, minVersion, upgradeRequired);
    }

    /** 认领：只返回已授权账号、计划已启动且到点的发布项；并发认领只有一个设备拿到同一项。 */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<TaskView> claim(String token, Integer limit) {
        ExecutorRepository.DeviceRow device = requireDevice(token);
        Instant now = Instant.now();
        requireCompatibleVersion(device);
        repo.touchHeartbeat(device.id(), device.version(), now);
        int size = limit == null ? claimLimit : Math.max(1, Math.min(limit, 20));
        List<ExecutorRepository.TerminalTask> tasks = repo.claimTerminal(device, size, now,
                Duration.ofSeconds(leaseSeconds));
        List<TaskView> views = new ArrayList<>(tasks.size());
        for (ExecutorRepository.TerminalTask task : tasks) {
            views.add(new TaskView(task.itemId(), task.attemptId(), task.attemptNo(), task.leaseEpoch(), task.planId(),
                    task.planName(), task.channelAccountId(), task.accountName(), task.accountIdentifier(),
                    task.channel(), task.contentType(), task.scheduledAt(), task.title(), task.description(),
                    task.leaseExpiresAt()));
        }
        return views;
    }

    /** 发送许可：写稳定的外部业务键并进入正在提交；重复调用返回冲突，不重复授权。 */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public BeginView begin(String token, String attemptId) {
        ExecutorRepository.DeviceRow device = requireDevice(token);
        requireCompatibleVersion(device);
        ExecutorRepository.AttemptContext context = repo.findAttempt(attemptId, device.id())
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null));
        PreviewRepository.ClaimedItem item = context.item();
        if (context.attemptLeaseEpoch() == null || context.attemptLeaseEpoch() != item.leaseEpoch()) {
            throw new BusinessException(ErrorCode.CONFLICT, "租约已失效，本次尝试不再发放发送许可");
        }
        PublishPlan plan = plans.findById(item.planId()).orElseThrow();
        if (!List.of("ACTIVE", "SCHEDULED").contains(plan.status())) {
            throw new BusinessException(ErrorCode.CONFLICT, "计划未处于进行状态，未发放发送许可");
        }
        String businessKey = "geo-" + item.id() + "-" + item.leaseEpoch();
        Instant now = Instant.now();
        boolean began = items.beginDispatch(item.id(), item.leaseEpoch(), businessKey, now,
                Duration.ofSeconds(leaseSeconds));
        if (!began) {
            throw new BusinessException(ErrorCode.CONFLICT, "发送许可已发放或租约已失效");
        }
        audit.record(new AuditRecorder.AuditEntry(device.tenantId(), device.id(), "executor.dispatch.begin",
                "publish_item", item.id(), null, Map.of("businessKey", businessKey, "attemptId", attemptId)));
        return new BeginView(attemptId, businessKey, now.plusSeconds(leaseSeconds));
    }

    /**
     * 续租：终端发布耗时长于默认租约时延长本次发送许可。
     * 只延长到期时间，不写状态、不增尝试、不改业务键；计划暂停/停止或租约代数已变时拒绝。
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ExtendView extend(String token, String attemptId) {
        ExecutorRepository.DeviceRow device = requireDevice(token);
        requireCompatibleVersion(device);
        repo.touchHeartbeat(device.id(), device.version(), Instant.now());
        ExecutorRepository.AttemptContext context = repo.findAttempt(attemptId, device.id())
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null));
        PreviewRepository.ClaimedItem item = context.item();
        if (context.attemptLeaseEpoch() == null || context.attemptLeaseEpoch() != item.leaseEpoch()) {
            throw new BusinessException(ErrorCode.CONFLICT, "租约已失效，本次尝试不再续租");
        }
        PublishPlan plan = plans.findById(item.planId()).orElseThrow();
        if (!List.of("ACTIVE", "SCHEDULED").contains(plan.status())) {
            throw new BusinessException(ErrorCode.CONFLICT, "计划未处于进行状态，未续租");
        }
        Instant now = Instant.now();
        if (!items.extendDispatch(item.id(), item.leaseEpoch(), now, Duration.ofSeconds(leaseSeconds))) {
            throw new BusinessException(ErrorCode.CONFLICT, "当前尝试不在提交中，不能续租");
        }
        return new ExtendView(attemptId, now.plusSeconds(leaseSeconds));
    }

    /** 结果回传：按稳定事件标识去重，重复回传返回已有状态，不重复改写发布项。 */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ReportView report(String token, String attemptId, ReportCommand command) {
        ExecutorRepository.DeviceRow device = requireDevice(token);
        ExecutorRepository.AttemptContext context = repo.findAttempt(attemptId, device.id())
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null));
        PreviewRepository.ClaimedItem item = context.item();
        if (context.attemptLeaseEpoch() == null || context.attemptLeaseEpoch() != item.leaseEpoch()) {
            throw new BusinessException(ErrorCode.CONFLICT, "租约已失效，本次回执不接受");
        }
        String outcome = normalizeOutcome(command.outcome());
        String note = blankToNull(command.note());
        if ("BLOCKED".equals(outcome) && note == null) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "上报阻塞须填写原因");
        }
        String eventId = blankToNull(command.eventId());
        if (eventId == null) {
            String base = context.externalBusinessKey() == null
                    ? "terminal-" + attemptId : context.externalBusinessKey();
            eventId = base + "-" + attemptId;
        }
        PublishExecutionService.ExecutorResultView result = execution.applyExecutorResult(eventId, item, outcome,
                blankToNull(command.externalId()), blankToNull(command.receiptUrl()), note, command.publishedAt(), true);
        if (!result.duplicate()) {
            audit.record(new AuditRecorder.AuditEntry(device.tenantId(), device.id(), "executor.report",
                    "publish_item", item.id(), null,
                    Map.of("outcome", outcome, "status", result.status(), "attemptId", attemptId)));
        }
        return new ReportView(result.itemId(), result.status(), result.duplicate());
    }

    // ------------------------------------------------------------------ 辅助

    private ExecutorRepository.DeviceRow requireDevice(String token) {
        if (token == null || token.isBlank()) {
            throw new BusinessException(ErrorCode.EXECUTOR_UNAUTHENTICATED, null);
        }
        ExecutorRepository.DeviceRow device = repo.findDeviceByCredential(ExecutorCodes.sha256(token.trim()))
                .orElseThrow(() -> new BusinessException(ErrorCode.EXECUTOR_UNAUTHENTICATED, null));
        if (!"ACTIVE".equals(device.status())) {
            throw new BusinessException(ErrorCode.EXECUTOR_UNAUTHENTICATED, "设备已撤销");
        }
        return device;
    }

    private ExecutorRepository.DeviceRow requireDeviceRecord(AuthenticatedOperator operator, String deviceId) {
        return repo.findDevice(deviceId).filter(d -> d.tenantId().equals(operator.tenantId()))
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null));
    }

    private void requireReadyDevice(ExecutorRepository.DeviceRow device, Instant now) {
        if (!"ACTIVE".equals(device.status())) {
            throw new BusinessException(ErrorCode.EXECUTOR_DEVICE_NOT_READY, "设备已撤销");
        }
        if (!isOnline(device, now)) {
            throw new BusinessException(ErrorCode.EXECUTOR_DEVICE_NOT_READY, "设备不在线，请先在终端启动");
        }
        requireCompatibleVersion(device);
    }

    private void requireCompatibleVersion(ExecutorRepository.DeviceRow device) {
        if (!ExecutorCodes.isAtLeast(device.version(), minVersion)) {
            throw new BusinessException(ErrorCode.EXECUTOR_VERSION_UNSUPPORTED, "最低版本 " + minVersion);
        }
    }

    private boolean isOnline(ExecutorRepository.DeviceRow device, Instant now) {
        return device.lastHeartbeatAt() != null
                && !device.lastHeartbeatAt().isBefore(now.minusSeconds(offlineSeconds));
    }

    private DeviceView toView(ExecutorRepository.DeviceRow device, Instant now) {
        List<GrantView> grants = repo.listGrants(device.id()).stream()
                .map(grant -> new GrantView(grant.accountId(), grant.accountName(), grant.accountIdentifier(),
                        grant.channel(), grant.status()))
                .toList();
        return new DeviceView(device.id(), device.name(), device.platform(), device.version(), device.status(),
                isOnline(device, now), device.lastHeartbeatAt(), device.lastError(), device.createdAt(), grants);
    }

    private List<String> normalizeAccounts(ClientProject project, List<String> accountIds) {
        if (accountIds == null || accountIds.isEmpty()) {
            return List.of();
        }
        Set<String> unique = new LinkedHashSet<>(accountIds);
        Map<String, ChannelAccount> known = new LinkedHashMap<>();
        for (ChannelAccount account : channels.listAccounts(project.tenantId(), project.id(), null, null, null, null)) {
            known.put(account.id(), account);
        }
        List<String> scoped = new ArrayList<>();
        for (String accountId : unique) {
            if (accountId == null || !known.containsKey(accountId)) {
                throw new BusinessException(ErrorCode.VALIDATION_FAILED, "账号不属于该项目: " + accountId);
            }
            scoped.add(accountId);
        }
        return scoped;
    }

    private String normalizeOutcome(String outcome) {
        String normalized = outcome == null ? "" : outcome.trim().toUpperCase(Locale.ROOT);
        if (!OUTCOMES.contains(normalized)) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "回传结果取值不受支持: " + outcome);
        }
        return normalized;
    }

    private String requireDeviceName(String name, String platform) {
        String value = blankToNull(name);
        if (value == null) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "设备名称不能为空");
        }
        return value.length() > 128 ? value.substring(0, 128) : value;
    }

    /** 平台名归一到列宽内的安全取值：只留大写字母、数字与下划线，避免超长或怪字符触发列宽错误。 */
    private String normalizePlatform(String platform) {
        String value = blankToNull(platform);
        if (value == null) {
            return "WINDOWS";
        }
        String sanitized = value.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9_]", "");
        if (sanitized.isEmpty()) {
            return "OTHER";
        }
        return sanitized.length() > 32 ? sanitized.substring(0, 32) : sanitized;
    }

    private List<String> readAccounts(String json) {
        try {
            return objectMapper.readValue(json, new TypeReference<List<String>>() { });
        } catch (Exception ex) {
            log.warn("配对码账号范围解析失败，按空范围处理", ex);
            return List.of();
        }
    }

    private String write(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ex) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, null);
        }
    }

    private String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
