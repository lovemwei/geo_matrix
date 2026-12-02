package cn.itence.geo.channel;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import cn.itence.geo.common.audit.AuditRecorder;
import cn.itence.geo.common.auth.AuthenticatedOperator;
import cn.itence.geo.common.error.BusinessException;
import cn.itence.geo.common.error.ErrorCode;
import cn.itence.geo.project.ClientProject;
import cn.itence.geo.project.ProjectAccessGuard;

/**
 * 渠道账号与分组：人工登记目标、授权状态、发布开关与当日额度。
 * 授权状态与发布开关独立：授权失效只置状态并关开关，不影响历史发布项。
 */
@Component
public class ChannelService {

    private static final int DEFAULT_DAILY_LIMIT = 20;

    private final ChannelRepository repository;
    private final ProjectAccessGuard guard;
    private final AuditRecorder audit;

    public ChannelService(ChannelRepository repository, ProjectAccessGuard guard, AuditRecorder audit) {
        this.repository = repository;
        this.guard = guard;
        this.audit = audit;
    }

    public record RegisterCommand(String projectId, String channel, String identifier, String displayName,
                                  String homeUrl, Integer dailyLimit) {
    }

    public record PatchCommand(String displayName, String homeUrl, Boolean publishEnabled, Integer dailyLimit,
                               String authStatus, String status) {
    }

    public record AccountResponse(String id, String projectId, String channel, String accountIdentifier,
                                  String displayName, String homeUrl, String source, String authStatus,
                                  boolean publishEnabled, int dailyLimit, String status, Instant createdAt,
                                  Instant updatedAt) {
        static AccountResponse of(ChannelAccount account) {
            return new AccountResponse(account.id(), account.projectId(), account.channel(),
                    account.accountIdentifier(), account.displayName(), account.homeUrl(), account.source(),
                    account.authStatus(), account.publishEnabled(), account.dailyLimit(), account.status(),
                    account.createdAt(), account.updatedAt());
        }
    }

    public record GroupView(String id, String projectId, String name, int version, List<String> accountIds,
                            Instant createdAt, Instant updatedAt) {
        static GroupView of(AccountGroup group) {
            return new GroupView(group.id(), group.projectId(), group.name(), group.version(), group.accountIds(),
                    group.createdAt(), group.updatedAt());
        }
    }

    public record GroupCommand(String projectId, String name) {
    }

    public record MembersCommand(int version, List<String> accountIds) {
    }

    @Transactional
    public AccountResponse registerManual(AuthenticatedOperator operator, RegisterCommand command) {
        ClientProject project = guard.requirePlanEditor(operator, command.projectId());
        String channel = ChannelValidation.channel(command.channel());
        String identifier = ChannelValidation.identifier(command.identifier());
        String displayName = ChannelValidation.displayName(command.displayName());
        String homeUrl = command.homeUrl() == null || command.homeUrl().isBlank() ? null : command.homeUrl().trim();
        int dailyLimit = ChannelValidation.dailyLimit(
                command.dailyLimit() == null ? DEFAULT_DAILY_LIMIT : command.dailyLimit(), DEFAULT_DAILY_LIMIT);

        Instant now = Instant.now();
        ChannelAccount account = new ChannelAccount(UUID.randomUUID().toString(), operator.tenantId(), project.id(),
                channel, identifier, displayName, homeUrl, "MANUAL", "ACTIVE", true, dailyLimit, null, "ACTIVE",
                operator.memberId(), now, now);
        try {
            repository.insertAccount(account);
        } catch (DuplicateKeyException duplicate) {
            throw new BusinessException(ErrorCode.CONFLICT, "同渠道下已存在相同账号标识");
        }
        String timezone = repository.tenantTimezone(operator.tenantId());
        repository.insertBucket(UUID.randomUUID().toString(), operator.tenantId(), project.id(), account.id(),
                dailyLimit, timezone, LocalDate.now(ZoneId.of(timezone)));
        audit.record(new AuditRecorder.AuditEntry(operator.tenantId(), operator.memberId(), "account.registered",
                "channel_account", account.id(), null,
                Map.of("projectId", project.id(), "channel", channel, "identifier", identifier,
                        "dailyLimit", dailyLimit)));
        return AccountResponse.of(account);
    }

    public List<AccountResponse> list(AuthenticatedOperator operator, String projectId, String channel,
                                      String authStatus, String status, String groupId) {
        ClientProject project = guard.requireViewable(operator, projectId);
        String normalizedChannel = channel == null || channel.isBlank() ? null : ChannelValidation.channel(channel);
        String normalizedAuth = ChannelValidation.authStatus(authStatus);
        String normalizedStatus = ChannelValidation.status(status);
        return repository.listAccounts(operator.tenantId(), project.id(), normalizedChannel, normalizedAuth,
                        normalizedStatus, groupId).stream()
                .map(AccountResponse::of)
                .collect(Collectors.toList());
    }

    @Transactional
    public AccountResponse patch(AuthenticatedOperator operator, String accountId, PatchCommand command) {
        ChannelAccount account = requireEditable(operator, accountId);
        String displayName = command.displayName() == null ? null : ChannelValidation.displayName(command.displayName());
        String homeUrl = command.homeUrl() == null ? null : (command.homeUrl().isBlank() ? "" : command.homeUrl().trim());
        String authStatus = ChannelValidation.authStatus(command.authStatus());
        String status = ChannelValidation.status(command.status());
        Integer dailyLimit = command.dailyLimit() == null ? null
                : ChannelValidation.dailyLimit(command.dailyLimit(), account.dailyLimit());
        if (Boolean.TRUE.equals(command.publishEnabled()) && "REVOKED".equals(authStatus)) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "授权已撤销的账号不能开启发布开关");
        }
        repository.updateAccount(account.id(), displayName, homeUrl, command.publishEnabled(), dailyLimit,
                authStatus, status);
        if (dailyLimit != null) {
            repository.updateBucketLimit(account.id(), dailyLimit);
        }
        audit.record(new AuditRecorder.AuditEntry(operator.tenantId(), operator.memberId(), "account.updated",
                "channel_account", account.id(), null, Map.of("publishEnabled",
                        command.publishEnabled() == null ? account.publishEnabled() : command.publishEnabled(),
                        "authStatus", authStatus == null ? account.authStatus() : authStatus)));
        return AccountResponse.of(repository.findAccount(account.id())
                .orElseThrow(() -> new BusinessException(ErrorCode.INTERNAL_ERROR, null)));
    }

    /** 撤销授权：置 REVOKED 并关闭发布开关，历史发布项不受影响。 */
    @Transactional
    public AccountResponse revoke(AuthenticatedOperator operator, String accountId) {
        ChannelAccount account = requireEditable(operator, accountId);
        repository.updateAccount(account.id(), null, null, false, null, "REVOKED", null);
        audit.record(new AuditRecorder.AuditEntry(operator.tenantId(), operator.memberId(), "account.revoked",
                "channel_account", account.id(), null, Map.of("channel", account.channel())));
        return AccountResponse.of(repository.findAccount(account.id())
                .orElseThrow(() -> new BusinessException(ErrorCode.INTERNAL_ERROR, null)));
    }

    public QuotaBucket quota(AuthenticatedOperator operator, String accountId) {
        ChannelAccount account = requireVisible(operator, accountId);
        String timezone = repository.tenantTimezone(operator.tenantId());
        ZoneId zone = ZoneId.of(timezone);
        LocalDate today = LocalDate.now(zone);
        int used = repository.reservedCount(account, today.atStartOfDay(zone).toInstant(),
                today.plusDays(1).atStartOfDay(zone).toInstant());
        return new QuotaBucket(account.dailyLimit(), used, Math.max(0, account.dailyLimit() - used), today, timezone);
    }

    public List<GroupView> listGroups(AuthenticatedOperator operator, String projectId) {
        ClientProject project = guard.requireViewable(operator, projectId);
        return repository.listGroups(operator.tenantId(), project.id()).stream()
                .map(GroupView::of).collect(Collectors.toList());
    }

    @Transactional
    public GroupView createGroup(AuthenticatedOperator operator, GroupCommand command) {
        ClientProject project = guard.requirePlanEditor(operator, command.projectId());
        String name = ChannelValidation.groupName(command.name());
        Instant now = Instant.now();
        AccountGroup group = new AccountGroup(UUID.randomUUID().toString(), operator.tenantId(), project.id(), name,
                1, now, now, List.of());
        try {
            repository.insertGroup(group);
        } catch (DuplicateKeyException duplicate) {
            throw new BusinessException(ErrorCode.CONFLICT, "同项目下已存在同名账号分组");
        }
        audit.record(new AuditRecorder.AuditEntry(operator.tenantId(), operator.memberId(), "account.group.created",
                "account_group", group.id(), null, Map.of("name", name)));
        return GroupView.of(group);
    }

    /** 更新成员：提交当前版本，版本不符返回冲突；成员必须属于同项目的账号。 */
    @Transactional
    public GroupView updateMembers(AuthenticatedOperator operator, String groupId, MembersCommand command) {
        AccountGroup group = repository.findGroup(groupId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null));
        if (!group.tenantId().equals(operator.tenantId())) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null);
        }
        guard.requirePlanEditor(operator, group.projectId());
        if (group.version() != command.version()) {
            throw new BusinessException(ErrorCode.ACCOUNT_GROUP_VERSION_STALE,
                    "分组当前版本为 " + group.version(), "刷新分组后再提交成员");
        }
        List<String> accountIds = ChannelValidation.groupMembers(command.accountIds());
        for (String accountId : accountIds) {
            ChannelAccount account = repository.findAccount(accountId)
                    .orElseThrow(() -> new BusinessException(ErrorCode.VALIDATION_FAILED, "账号不存在: " + accountId));
            if (!account.projectId().equals(group.projectId())) {
                throw new BusinessException(ErrorCode.VALIDATION_FAILED, "账号不属于该分组所在项目: " + accountId);
            }
        }
        repository.clearMembers(group.id());
        accountIds.forEach(accountId -> repository.addMember(group.id(), accountId));
        repository.bumpVersion(group.id(), group.version() + 1);
        audit.record(new AuditRecorder.AuditEntry(operator.tenantId(), operator.memberId(),
                "account.group.members.updated", "account_group", group.id(), null,
                Map.of("memberCount", accountIds.size(), "version", group.version() + 1)));
        return GroupView.of(repository.findGroup(group.id())
                .orElseThrow(() -> new BusinessException(ErrorCode.INTERNAL_ERROR, null)));
    }

    private ChannelAccount requireVisible(AuthenticatedOperator operator, String accountId) {
        ChannelAccount account = repository.findAccount(accountId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null));
        if (!account.tenantId().equals(operator.tenantId())) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null);
        }
        guard.requireViewable(operator, account.projectId());
        return account;
    }

    private ChannelAccount requireEditable(AuthenticatedOperator operator, String accountId) {
        ChannelAccount account = requireVisible(operator, accountId);
        guard.requirePlanEditor(operator, account.projectId());
        return account;
    }
}
