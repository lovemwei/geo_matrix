package cn.itence.geo.channel;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * 本地确定性替身：不触达真实平台，用于把授权、提交、查询、回调与取消链路跑通。
 * 支持按账号标识注入故障：__reject 明确拒绝、__unknown 结果未知。
 * 通过 geo.channel.provider=stub 启用（默认）。
 */
@Component
@ConditionalOnProperty(name = "geo.channel.provider", havingValue = "stub", matchIfMissing = true)
public class StubChannelAdapter implements ChannelAdapter {

    /** 通配所有渠道：仅在 geo.channel.provider=stub 时被注册，注册表启动时会打印替身告警。 */
    @Override
    public String channel() {
        return WILDCARD_CHANNEL;
    }

    @Override
    public String provider() {
        return "stub";
    }

    @Override
    public AuthorizeResult authorize(AuthorizeRequest request) {
        String url = "https://auth.stub.local/authorize?state=" + request.state()
                + "&account=" + request.accountIdentifier();
        return new AuthorizeResult(url, request.state(), "本地替身授权地址");
    }

    @Override
    public TokenResult exchangeCode(AuthorizeRequest request, String code) {
        return new TokenResult("stub-token-" + UUID.randomUUID().toString().substring(0, 8),
                Instant.now().plusSeconds(3600));
    }

    @Override
    public ContentCheck validateContent(ContentRequest request) {
        List<String> issues = new java.util.ArrayList<>();
        if (request.title() == null || request.title().isBlank()) {
            issues.add("标题为空");
        }
        if (issues.isEmpty()) {
            return ContentCheck.ok();
        }
        return ContentCheck.invalid(issues);
    }

    @Override
    public SubmitResult submit(SubmitRequest request) {
        if (request.title() == null || request.title().isBlank()) {
            return SubmitResult.rejected("稿件缺少标题，无法提交到平台");
        }
        String lower = request.accountIdentifier() == null ? ""
                : request.accountIdentifier().toLowerCase(Locale.ROOT);
        if (lower.contains("__unknown")) {
            return SubmitResult.unknown("替身模拟：投递已发出但回执未返回");
        }
        if (lower.contains("__reject") || lower.contains("__fail")) {
            return SubmitResult.rejected("替身模拟：平台明确拒绝本次提交");
        }
        String externalId = "stub-" + UUID.randomUUID().toString().substring(0, 8);
        if (request.scheduledAt() != null) {
            // 原生定时：平台接收排期并返回计划标识，作品尚未发布
            return SubmitResult.delivered(externalId,
                    "https://receipt.local.example/" + request.accountIdentifier() + "/" + externalId,
                    "stub-native-" + UUID.randomUUID().toString().substring(0, 8));
        }
        return SubmitResult.delivered(externalId,
                "https://receipt.local.example/" + request.accountIdentifier() + "/" + externalId, null);
    }

    @Override
    public ResultQuery queryResult(QueryRequest request) {
        return new ResultQuery(QueryOutcome.DELIVERED, request.externalId(),
                "https://receipt.local.example/" + request.accountIdentifier() + "/" + request.externalId(),
                Instant.now(), null);
    }

    @Override
    public Event parseWebhook(String raw, String channel) {
        return new Event(null, null, null, null, null, null, raw);
    }

    @Override
    public boolean supportsCancel() {
        return true;
    }

    @Override
    public CancelResult cancel(CancelRequest request) {
        return new CancelResult(true, null);
    }
}
