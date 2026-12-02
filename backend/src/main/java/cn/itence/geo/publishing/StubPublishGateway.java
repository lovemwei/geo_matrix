package cn.itence.geo.publishing;

import java.util.UUID;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * 本地替身：不触达真实平台，返回可追溯的凭证号与回执地址，
 * 用于把执行链路、重试与记录跑通；生产通过 {@code geo.publish.provider} 换实现。
 */
@Component
@ConditionalOnProperty(name = "geo.publish.provider", havingValue = "stub", matchIfMissing = true)
public class StubPublishGateway implements PublishGateway {

    @Override
    public DeliveryResult deliver(DeliveryRequest request) {
        if (request.draftTitle() == null || request.draftTitle().isBlank()) {
            return DeliveryResult.failed("稿件缺少标题，无法提交到平台");
        }
        String externalId = "stub-" + UUID.randomUUID().toString().substring(0, 8);
        return DeliveryResult.delivered(externalId,
                "https://receipt.local.example/" + request.channelAccountId() + "/" + externalId);
    }
}
