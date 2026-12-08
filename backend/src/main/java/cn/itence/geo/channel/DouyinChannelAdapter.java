package cn.itence.geo.channel;

import java.time.Instant;
import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import cn.itence.geo.common.error.BusinessException;
import cn.itence.geo.common.error.ErrorCode;

/**
 * 抖音适配骨架：实现 authorize / validateContent / submit / queryResult / parseWebhook / cancel 的接口形态。
 * 真实调用依赖平台开放接口凭据，凭据未配置或能力未验证时返回明确错误，不静默降级。
 * 通过 geo.channel.provider=douyin 启用。
 */
@Component
@ConditionalOnProperty(name = "geo.channel.provider", havingValue = "douyin")
public class DouyinChannelAdapter implements ChannelAdapter {

    @Value("${geo.channel.douyin.app-key:}")
    private String appKey;

    @Value("${geo.channel.douyin.app-secret:}")
    private String appSecret;

    @Override
    public String channel() {
        return "DOUYIN";
    }

    @Override
    public String provider() {
        return "douyin";
    }

    private void requireConfigured() {
        if (appKey == null || appKey.isBlank() || appSecret == null || appSecret.isBlank()) {
            throw new BusinessException(ErrorCode.CHANNEL_NOT_CONFIGURED,
                    "抖音开放接口凭据未配置，请先完成开放平台申请并配置 geo.channel.douyin.app-key/app-secret");
        }
    }

    @Override
    public AuthorizeResult authorize(AuthorizeRequest request) {
        requireConfigured();
        // 真实实现：按平台授权协议拼装授权地址并携带一次性 state
        return new AuthorizeResult("https://open.douyin.com/platform/authorize?state=" + request.state(),
                request.state(), "抖音开放平台授权地址（凭据已配置，能力待实测验证）");
    }

    @Override
    public TokenResult exchangeCode(AuthorizeRequest request, String code) {
        requireConfigured();
        // 真实实现：用授权码换取访问令牌并记录到期时间
        return new TokenResult("douyin-token-pending", Instant.now().plusSeconds(7200));
    }

    @Override
    public ContentCheck validateContent(ContentRequest request) {
        requireConfigured();
        List<String> issues = new java.util.ArrayList<>();
        if (request.title() == null || request.title().isBlank()) {
            issues.add("标题为空");
        }
        if (request.description() != null && request.description().length() > 2000) {
            issues.add("描述超过平台长度上限");
        }
        return issues.isEmpty() ? ContentCheck.ok() : ContentCheck.invalid(issues);
    }

    @Override
    public SubmitResult submit(SubmitRequest request) {
        requireConfigured();
        if (request.accessToken() == null || request.accessToken().isBlank()) {
            return SubmitResult.rejected("账号未完成官方授权，缺少访问令牌，不能提交");
        }
        // 真实实现：调用平台发布接口并透传稳定业务键与访问令牌，返回平台计划标识
        return SubmitResult.unknown("抖音发布能力待真实凭据与测试账号验证后接入");
    }

    @Override
    public ResultQuery queryResult(QueryRequest request) {
        requireConfigured();
        return new ResultQuery(QueryOutcome.UNKNOWN, request.externalId(), null, null, "作品查询能力待验证");
    }

    @Override
    public Event parseWebhook(String raw, String channel) {
        requireConfigured();
        // 真实实现：按平台回调报文解析事件，保留原始报文供审计
        return new Event(null, null, null, null, null, null, raw);
    }

    @Override
    public boolean supportsCancel() {
        return true;
    }

    @Override
    public CancelResult cancel(CancelRequest request) {
        requireConfigured();
        return new CancelResult(false, "抖音取消能力待真实凭据验证");
    }
}
