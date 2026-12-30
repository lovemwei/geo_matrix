package cn.itence.geo.delivery;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import cn.itence.geo.channel.ChannelAccount;
import cn.itence.geo.channel.ChannelAdapter;
import cn.itence.geo.channel.ChannelAdapterRegistry;
import cn.itence.geo.channel.ChannelCredentialService;
import cn.itence.geo.channel.ChannelRepository;
import cn.itence.geo.common.audit.AuditRecorder;
import cn.itence.geo.common.auth.AuthenticatedOperator;
import cn.itence.geo.common.error.BusinessException;
import cn.itence.geo.common.error.ErrorCode;
import cn.itence.geo.project.ClientProject;
import cn.itence.geo.project.ProjectAccessGuard;

/**
 * 私信聚合与自动回复（设计文档 §11）：读取与回复按渠道能力位分别开放。
 * 渠道未开放对应能力时返回 409 CHANNEL_CAPABILITY_UNAVAILABLE，界面据此隐藏入口；
 * 回复失败不静默降级，原样回传平台原因。
 */
@Component
public class DeliveryService {

    private final DeliveryRepository messages;
    private final ChannelRepository channels;
    private final ChannelAdapterRegistry adapters;
    private final ChannelCredentialService credentials;
    private final ProjectAccessGuard guard;
    private final AuditRecorder audit;

    public DeliveryService(DeliveryRepository messages, ChannelRepository channels, ChannelAdapterRegistry adapters,
                           ChannelCredentialService credentials, ProjectAccessGuard guard, AuditRecorder audit) {
        this.messages = messages;
        this.channels = channels;
        this.adapters = adapters;
        this.credentials = credentials;
        this.guard = guard;
        this.audit = audit;
    }

    public record CapabilityView(String accountId, String displayName, String channel, String authStatus,
                                 boolean readEnabled, boolean replyEnabled, String lastSyncedAt, String lastError,
                                 long unread) {
    }

    public record MessageView(String id, String accountId, String accountName, String channel,
                              String conversationId, String direction, String senderName, String content,
                              Instant sentAt, Instant readAt, Instant repliedAt) {
    }

    public record SyncResult(int fetched, int stored, String cursor, Instant syncedAt) {
    }

    public record SyncCommand(String projectId, String accountId) {
    }

    public record RuleCommand(String projectId, String accountId, String matchType, List<String> keywords,
                              String replyText, Boolean enabled, Integer priority) {
    }

    public record RuleResponse(String id, String projectId, String accountId, String matchType,
                               List<String> keywords, String replyText, boolean enabled, int priority,
                               Instant createdAt) {
    }

    public record LogResponse(String id, String accountId, String ruleId, String messageId, String replyText,
                              String status, String error, Instant createdAt) {
    }

    /** 账号能力与同步状态：页面用它决定是否显示"同步"与"回复"。 */
    public List<CapabilityView> capabilities(AuthenticatedOperator operator, String projectId) {
        ClientProject project = guard.requireViewable(operator, projectId);
        List<CapabilityView> result = new ArrayList<>();
        for (ChannelAccount account : channels.listAccounts(operator.tenantId(), project.id(), null, null, null, null)) {
            // 某个渠道没有适配实现时只把该账号标成不可用，不让整页能力查询失败
            boolean read = false;
            boolean reply = false;
            try {
                ChannelAdapter adapter = adapters.forChannel(account.channel());
                read = adapter.supports(ChannelAdapter.Capability.MESSAGE_READ);
                reply = adapter.supports(ChannelAdapter.Capability.MESSAGE_REPLY);
            } catch (BusinessException ex) {
                read = false;
                reply = false;
            }
            DeliveryRepository.SyncState state = messages.findSync(account.id()).orElse(null);
            result.add(new CapabilityView(account.id(), account.displayName(), account.channel(),
                    account.authStatus(), read, reply,
                    state == null || state.lastSyncedAt() == null ? null : state.lastSyncedAt().toString(),
                    state == null ? null : state.lastError(), messages.countUnread(account.id())));
        }
        return result;
    }

    public List<MessageView> list(AuthenticatedOperator operator, String projectId, String accountId,
                                  boolean unreadOnly, Integer limit) {
        ClientProject project = guard.requireViewable(operator, projectId);
        int size = limit == null ? 50 : Math.min(Math.max(limit, 1), 200);
        String normalizedAccount = accountId == null || accountId.isBlank() ? null : accountId.trim();
        if (normalizedAccount != null) {
            requireAccount(operator, project.id(), normalizedAccount);
        }
        Map<String, String> names = accountNames(operator, project.id());
        return messages.listMessages(operator.tenantId(), project.id(), normalizedAccount, unreadOnly, size).stream()
                .map(row -> toView(row, names))
                .toList();
    }

    /** 同步私信：能力未开放时明确失败，游标与错误都写回同步表。 */
    @Transactional
    public SyncResult sync(AuthenticatedOperator operator, SyncCommand command) {
        ClientProject project = guard.requireViewable(operator, command.projectId());
        ChannelAccount account = requireAccount(operator, project.id(), command.accountId());
        ChannelAdapter adapter = adapters.forChannel(account.channel());
        if (!adapter.supports(ChannelAdapter.Capability.MESSAGE_READ)) {
            throw new BusinessException(ErrorCode.CHANNEL_CAPABILITY_UNAVAILABLE,
                    "渠道 " + account.channel() + " 未开放私信读取能力");
        }
        String token = credentials.find(account.id()).map(ChannelCredentialService.Credential::token).orElse(null);
        DeliveryRepository.SyncState state = messages.findSync(account.id()).orElse(null);
        String cursor = state == null ? null : state.cursor();
        ChannelAdapter.MessageSyncResult result;
        try {
            result = adapter.fetchMessages(new ChannelAdapter.MessageSyncRequest(account.accountIdentifier(),
                    account.channel(), cursor, 20, token));
        } catch (RuntimeException ex) {
            messages.upsertSync(account.id(), operator.tenantId(), project.id(), cursor,
                    ex.getMessage() == null ? "同步失败" : ex.getMessage());
            throw ex;
        }
        Instant now = Instant.now();
        int stored = 0;
        for (ChannelAdapter.RemoteMessage remote : result.messages()) {
            try {
                messages.insertMessage(new ChannelMessage(UUID.randomUUID().toString(), operator.tenantId(),
                        project.id(), account.id(), account.channel(), remote.conversationId(),
                        remote.messageId(), remote.direction() == null ? "IN" : remote.direction(),
                        remote.senderName(), remote.content() == null ? "" : remote.content(),
                        remote.sentAt() == null ? now : remote.sentAt(), null, null, now));
                stored++;
            } catch (DuplicateKeyException duplicate) {
                // 同一账号同一平台消息号只入库一次
            }
        }
        messages.upsertSync(account.id(), operator.tenantId(), project.id(), result.nextCursor(), null);
        audit.record(new AuditRecorder.AuditEntry(operator.tenantId(), operator.memberId(), "message.synced",
                "channel_account", account.id(), null, Map.of("fetched", result.messages().size(),
                        "stored", stored, "channel", account.channel())));
        return new SyncResult(result.messages().size(), stored, result.nextCursor(), now);
    }

    @Transactional
    public MessageView markRead(AuthenticatedOperator operator, String messageId) {
        ChannelMessage message = requireMessage(operator, messageId);
        messages.markRead(message.id());
        return toView(messages.findMessage(message.id()).orElse(message), accountNames(operator, message.projectId()));
    }

    /** 人工回复：与自动回复共用适配器端口，回复内容写回同一会话。 */
    @Transactional
    public MessageView reply(AuthenticatedOperator operator, String messageId, String content) {
        String trimmed = content == null ? "" : content.trim();
        if (trimmed.isEmpty() || trimmed.length() > 1000) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "回复内容需为 1～1000 个字符");
        }
        ChannelMessage message = requireMessage(operator, messageId);
        guard.requirePlanEditor(operator, message.projectId());
        ChannelAccount account = requireAccount(operator, message.projectId(), message.accountId());
        ChannelAdapter adapter = adapters.forChannel(account.channel());
        if (!adapter.supports(ChannelAdapter.Capability.MESSAGE_REPLY)) {
            throw new BusinessException(ErrorCode.CHANNEL_CAPABILITY_UNAVAILABLE,
                    "渠道 " + account.channel() + " 未开放私信回复能力");
        }
        String token = credentials.find(account.id()).map(ChannelCredentialService.Credential::token).orElse(null);
        ChannelAdapter.ReplyResult result = adapter.reply(new ChannelAdapter.ReplyRequest(message.conversationId(),
                account.accountIdentifier(), account.channel(), trimmed, token));
        if (!result.delivered()) {
            throw new BusinessException(ErrorCode.CONFLICT, "回复未送达",
                    result.error() == null ? null : result.error());
        }
        Instant now = Instant.now();
        try {
            messages.insertMessage(new ChannelMessage(UUID.randomUUID().toString(), message.tenantId(),
                    message.projectId(), message.accountId(), message.channel(), message.conversationId(),
                    result.messageId() == null ? "out-" + UUID.randomUUID() : result.messageId(), "OUT",
                    operator.displayName(), trimmed, now, now, null, now));
        } catch (DuplicateKeyException duplicate) {
            // 平台返回的消息号已入库时只更新原消息的回复时间
        }
        messages.markReplied(message.id(), now);
        audit.record(new AuditRecorder.AuditEntry(operator.tenantId(), operator.memberId(), "message.replied",
                "channel_message", message.id(), null, Map.of("channel", message.channel(),
                        "length", trimmed.length())));
        return toView(messages.findMessage(message.id()).orElse(message), accountNames(operator, message.projectId()));
    }

    public List<RuleResponse> listRules(AuthenticatedOperator operator, String projectId) {
        ClientProject project = guard.requireViewable(operator, projectId);
        return messages.listRules(operator.tenantId(), project.id()).stream().map(DeliveryService::toRule).toList();
    }

    @Transactional
    public RuleResponse createRule(AuthenticatedOperator operator, RuleCommand command) {
        ClientProject project = guard.requirePlanEditor(operator, command.projectId());
        String accountId = resolveRuleAccount(operator, project.id(), command.accountId());
        String matchType = requireMatchType(command.matchType());
        List<String> keywords = normalizeKeywords(matchType, command.keywords());
        String replyText = requireReplyText(command.replyText());
        Instant now = Instant.now();
        AutoReplyRule rule = new AutoReplyRule(UUID.randomUUID().toString(), operator.tenantId(), project.id(),
                accountId, matchType, keywords.isEmpty() ? null : String.join(",", keywords), replyText,
                command.enabled() == null || command.enabled(), requirePriority(command.priority()),
                operator.memberId(), now, now);
        messages.insertRule(rule);
        audit.record(new AuditRecorder.AuditEntry(operator.tenantId(), operator.memberId(), "auto.reply.created",
                "auto_reply_rule", rule.id(), null, Map.of("matchType", matchType, "keywords", keywords.size())));
        return toRule(rule);
    }

    @Transactional
    public RuleResponse updateRule(AuthenticatedOperator operator, String ruleId, RuleCommand command) {
        AutoReplyRule existing = requireRule(operator, ruleId);
        guard.requirePlanEditor(operator, existing.projectId());
        String accountId = resolveRuleAccount(operator, existing.projectId(), command.accountId());
        String matchType = command.matchType() == null ? existing.matchType() : requireMatchType(command.matchType());
        List<String> keywords = command.keywords() == null ? existing.keywordList()
                : normalizeKeywords(matchType, command.keywords());
        String replyText = command.replyText() == null ? existing.replyText() : requireReplyText(command.replyText());
        boolean enabled = command.enabled() == null ? existing.enabled() : command.enabled();
        int priority = command.priority() == null ? existing.priority() : requirePriority(command.priority());
        AutoReplyRule updated = new AutoReplyRule(existing.id(), existing.tenantId(), existing.projectId(), accountId,
                matchType, keywords.isEmpty() ? null : String.join(",", keywords), replyText, enabled, priority,
                existing.createdBy(), existing.createdAt(), Instant.now());
        messages.updateRule(updated);
        audit.record(new AuditRecorder.AuditEntry(operator.tenantId(), operator.memberId(), "auto.reply.updated",
                "auto_reply_rule", ruleId, null, Map.of("enabled", enabled, "priority", priority)));
        return toRule(updated);
    }

    @Transactional
    public void deleteRule(AuthenticatedOperator operator, String ruleId) {
        AutoReplyRule rule = requireRule(operator, ruleId);
        guard.requirePlanEditor(operator, rule.projectId());
        messages.deleteRule(rule.id());
        audit.record(new AuditRecorder.AuditEntry(operator.tenantId(), operator.memberId(), "auto.reply.deleted",
                "auto_reply_rule", rule.id(), null, Map.of()));
    }

    public List<LogResponse> logs(AuthenticatedOperator operator, String projectId, Integer limit) {
        ClientProject project = guard.requireViewable(operator, projectId);
        int size = limit == null ? 50 : Math.min(Math.max(limit, 1), 200);
        return messages.listLogs(operator.tenantId(), project.id(), size).stream()
                .map(row -> new LogResponse(row.id(), row.accountId(), row.ruleId(), row.messageId(),
                        row.replyText(), row.status(), row.error(), row.createdAt()))
                .toList();
    }

    private Map<String, String> accountNames(AuthenticatedOperator operator, String projectId) {
        Map<String, String> names = new java.util.LinkedHashMap<>();
        for (ChannelAccount account : channels.listAccounts(operator.tenantId(), projectId, null, null, null, null)) {
            names.put(account.id(), account.displayName());
        }
        return names;
    }

    private MessageView toView(ChannelMessage message, Map<String, String> names) {
        return new MessageView(message.id(), message.accountId(),
                names.getOrDefault(message.accountId(), message.accountId()), message.channel(),
                message.conversationId(), message.direction(), message.senderName(), message.content(),
                message.sentAt(), message.readAt(), message.repliedAt());
    }

    private ChannelMessage requireMessage(AuthenticatedOperator operator, String messageId) {
        ChannelMessage message = messages.findMessage(messageId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null));
        if (!message.tenantId().equals(operator.tenantId())) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null);
        }
        guard.requireViewable(operator, message.projectId());
        return message;
    }

    private ChannelAccount requireAccount(AuthenticatedOperator operator, String projectId, String accountId) {
        if (accountId == null || accountId.isBlank()) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "请选择发布账号");
        }
        return channels.findAccount(accountId.trim())
                .filter(row -> operator.tenantId().equals(row.tenantId()) && projectId.equals(row.projectId()))
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, "账号不存在或不可访问"));
    }

    private AutoReplyRule requireRule(AuthenticatedOperator operator, String ruleId) {
        AutoReplyRule rule = messages.findRule(ruleId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null));
        if (!rule.tenantId().equals(operator.tenantId())) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null);
        }
        return rule;
    }

    private String resolveRuleAccount(AuthenticatedOperator operator, String projectId, String accountId) {
        if (accountId == null || accountId.isBlank()) {
            return null;
        }
        return requireAccount(operator, projectId, accountId).id();
    }

    private String requireMatchType(String value) {
        String normalized = value == null ? "" : value.trim().toUpperCase();
        if (!AutoReplyRule.MATCH_TYPES.contains(normalized)) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "匹配方式需为 KEYWORD 或 DEFAULT");
        }
        return normalized;
    }

    private List<String> normalizeKeywords(String matchType, List<String> keywords) {
        List<String> cleaned = keywords == null ? List.of() : keywords.stream()
                .filter(item -> item != null && !item.isBlank())
                .map(String::trim)
                .distinct()
                .toList();
        if ("KEYWORD".equals(matchType) && cleaned.isEmpty()) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "关键词规则至少需要 1 个关键词");
        }
        if (cleaned.size() > 20 || cleaned.stream().anyMatch(item -> item.length() > 20)) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "关键词最多 20 个、每个不超过 20 字");
        }
        return cleaned;
    }

    private String requireReplyText(String value) {
        String trimmed = value == null ? "" : value.trim();
        if (trimmed.isEmpty() || trimmed.length() > 1000) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "回复文案需为 1～1000 个字符");
        }
        return trimmed;
    }

    private int requirePriority(Integer value) {
        int priority = value == null ? 100 : value;
        if (priority < 0 || priority > 1000) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "优先级需在 0～1000 之间");
        }
        return priority;
    }

    private static RuleResponse toRule(AutoReplyRule rule) {
        return new RuleResponse(rule.id(), rule.projectId(), rule.accountId(), rule.matchType(),
                rule.keywordList(), rule.replyText(), rule.enabled(), rule.priority(), rule.createdAt());
    }
}
