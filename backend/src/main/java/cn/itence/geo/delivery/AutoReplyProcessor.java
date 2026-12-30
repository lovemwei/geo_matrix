package cn.itence.geo.delivery;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import cn.itence.geo.channel.ChannelAccount;
import cn.itence.geo.channel.ChannelAdapter;
import cn.itence.geo.channel.ChannelAdapterRegistry;
import cn.itence.geo.channel.ChannelCredentialService;
import cn.itence.geo.channel.ChannelRepository;
import cn.itence.geo.common.audit.AuditRecorder;

/**
 * 自动回复执行：按账号专属规则优先、项目级规则兜底的顺序匹配，命中后经适配器发送并记日志。
 * 一条消息只处理一次（日志唯一约束兜底）；渠道未开放回复能力时记 SKIPPED，界面据此提示。
 */
@Component
public class AutoReplyProcessor {

    private static final Logger log = LoggerFactory.getLogger(AutoReplyProcessor.class);

    private final DeliveryRepository messages;
    private final ChannelRepository channels;
    private final ChannelAdapterRegistry adapters;
    private final ChannelCredentialService credentials;
    private final AuditRecorder audit;
    private final String tenantFilter;

    public AutoReplyProcessor(DeliveryRepository messages, ChannelRepository channels,
                              ChannelAdapterRegistry adapters, ChannelCredentialService credentials,
                              AuditRecorder audit,
                              @Value("${geo.delivery.auto-reply.tenant-id:}") String tenantFilter) {
        this.messages = messages;
        this.channels = channels;
        this.adapters = adapters;
        this.credentials = credentials;
        this.audit = audit;
        this.tenantFilter = tenantFilter == null || tenantFilter.isBlank() ? null : tenantFilter.trim();
    }

    /** 处理一批待回复消息，返回本轮处理条数；配置了租户分片时只处理该租户的消息。 */
    public int processBatch(int limit) {
        List<ChannelMessage> pending = messages.pendingAutoReply(limit, tenantFilter);
        int handled = 0;
        for (ChannelMessage message : pending) {
            // 先用日志唯一键抢占：多 Worker 并发时只有第一个能处理同一条消息，避免重复回复
            if (!messages.claimLog(message.tenantId(), message.projectId(), message.accountId(), message.id())) {
                continue;
            }
            try {
                handle(message);
                handled++;
            } catch (RuntimeException ex) {
                log.warn("自动回复处理失败 message={}: {}", message.id(), ex.getMessage());
                finish(message, null, null, "FAILED", ex.getMessage());
            }
        }
        return handled;
    }

    private void handle(ChannelMessage message) {
        ChannelAccount account = channels.findAccount(message.accountId()).orElse(null);
        if (account == null) {
            finish(message, null, null, "SKIPPED", "账号已删除");
            return;
        }
        List<AutoReplyRule> candidates = messages.matchCandidates(message.tenantId(), message.projectId(),
                message.accountId());
        AutoReplyRule rule = match(candidates, message.content());
        if (rule == null) {
            finish(message, null, null, "SKIPPED", "没有命中任何规则");
            return;
        }
        ChannelAdapter adapter = adapters.forChannel(account.channel());
        if (!adapter.supports(ChannelAdapter.Capability.MESSAGE_REPLY)) {
            finish(message, rule.id(), rule.replyText(), "SKIPPED", "渠道未开放私信回复能力");
            return;
        }
        String token = credentials.find(account.id()).map(ChannelCredentialService.Credential::token).orElse(null);
        ChannelAdapter.ReplyResult result = adapter.reply(new ChannelAdapter.ReplyRequest(message.conversationId(),
                account.accountIdentifier(), account.channel(), rule.replyText(), token));
        if (!result.delivered()) {
            finish(message, rule.id(), rule.replyText(), "FAILED",
                    result.error() == null ? "平台未接收回复" : result.error());
            return;
        }
        Instant now = Instant.now();
        try {
            messages.insertMessage(new ChannelMessage(UUID.randomUUID().toString(), message.tenantId(),
                    message.projectId(), message.accountId(), message.channel(), message.conversationId(),
                    result.messageId() == null ? "auto-" + UUID.randomUUID() : result.messageId(), "OUT",
                    account.displayName(), rule.replyText(), now, now, null, now));
        } catch (org.springframework.dao.DuplicateKeyException duplicate) {
            // 平台返回的消息号已存在时只记日志
        }
        messages.markReplied(message.id(), now);
        finish(message, rule.id(), rule.replyText(), "SENT", null);
        audit.record(new AuditRecorder.AuditEntry(message.tenantId(), null, "message.auto_replied",
                "channel_message", message.id(), null, Map.of("ruleId", rule.id(),
                        "channel", message.channel())));
    }

    /** 账号专属规则优先，其次项目级；同层按 priority 升序（候选已排序）。 */
    AutoReplyRule match(List<AutoReplyRule> candidates, String content) {
        for (AutoReplyRule rule : candidates) {
            if (rule.accountId() != null && hits(rule, content)) {
                return rule;
            }
        }
        for (AutoReplyRule rule : candidates) {
            if (rule.accountId() == null && hits(rule, content)) {
                return rule;
            }
        }
        return null;
    }

    private boolean hits(AutoReplyRule rule, String content) {
        if ("DEFAULT".equals(rule.matchType())) {
            return true;
        }
        String lower = content == null ? "" : content.toLowerCase(Locale.ROOT);
        return rule.keywordList().stream()
                .map(keyword -> keyword.toLowerCase(Locale.ROOT))
                .anyMatch(lower::contains);
    }

    /** 更新抢占行；写失败只记日志，不影响已经发出的回复。 */
    private void finish(ChannelMessage message, String ruleId, String replyText, String status, String error) {
        try {
            messages.finishLog(message.id(), status, ruleId, replyText, error);
        } catch (RuntimeException ex) {
            log.warn("自动回复日志更新失败 message={}: {}", message.id(), ex.getMessage());
        }
    }
}
