package cn.itence.geo.publishing;

import java.util.UUID;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * 本地替身：不触达真实平台，返回可追溯的凭证号与回执地址，
 * 用于把执行链路、重试、结果未知与记录跑通；生产通过 {@code geo.publish.provider} 换实现。
 *
 * <p>支持按账号标识注入故障：含 {@code __reject} 明确拒绝、{@code __unknown} 结果未知、
 * {@code __fail} 等同拒绝，便于验证恢复与去重。
 */
@Component
@ConditionalOnProperty(name = "geo.publish.provider", havingValue = "stub", matchIfMissing = true)
public class StubPublishGateway implements PublishGateway {

    @Override
    public DeliveryResult deliver(DeliveryRequest request) {
        if (request.draftTitle() == null || request.draftTitle().isBlank()) {
            return DeliveryResult.rejected("稿件缺少标题，无法提交到平台");
        }
        String marker = request.accountIdentifier() == null ? "" : request.accountIdentifier();
        String lower = marker.toLowerCase(java.util.Locale.ROOT);
        if (lower.contains("__unknown")) {
            return DeliveryResult.unknown("替身模拟：投递已发出但回执未返回");
        }
        if (lower.contains("__reject") || lower.contains("__fail")) {
            return DeliveryResult.rejected("替身模拟：平台明确拒绝本次提交");
        }
        String externalId = "stub-" + UUID.randomUUID().toString().substring(0, 8);
        return DeliveryResult.delivered(externalId,
                "https://receipt.local.example/" + request.channelAccountId() + "/" + externalId);
    }
}
