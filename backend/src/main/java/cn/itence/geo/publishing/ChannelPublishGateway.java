package cn.itence.geo.publishing;

import java.util.List;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import cn.itence.geo.channel.ChannelAdapter;
import cn.itence.geo.channel.ChannelAdapterRegistry;
import cn.itence.geo.channel.ChannelCredentialService;

/**
 * 渠道适配发布网关：通过统一适配接口提交内容，先校验内容再投递。
 * 通过 geo.publish.provider=channel 启用，与本地替身网关并存，按配置切换。
 */
@Component
@ConditionalOnProperty(name = "geo.publish.provider", havingValue = "channel")
public class ChannelPublishGateway implements PublishGateway {

    private final ChannelAdapterRegistry registry;
    private final ChannelCredentialService credentials;

    public ChannelPublishGateway(ChannelAdapterRegistry registry, ChannelCredentialService credentials) {
        this.registry = registry;
        this.credentials = credentials;
    }

    @Override
    public DeliveryResult deliver(DeliveryRequest request) {
        ChannelAdapter adapter = registry.forChannel(request.channel());
        var check = adapter.validateContent(new ChannelAdapter.ContentRequest(request.contentType(),
                request.draftTitle(), request.description(), List.of()));
        if (!check.valid()) {
            return DeliveryResult.failed("内容校验未通过: " + String.join("; ", check.issues()));
        }
        // 令牌由账号上的加密引用解密得到；缺失或过期时传空，由适配实现决定是否拒绝
        String accessToken = credentials.find(request.channelAccountId())
                .map(ChannelCredentialService.Credential::token)
                .orElse(null);
        var submit = adapter.submit(new ChannelAdapter.SubmitRequest(request.itemId(), request.accountIdentifier(),
                request.channel(), request.contentType(), request.draftTitle(), request.description(),
                request.businessKey() == null ? "" : request.businessKey(), accessToken, null));
        return switch (submit.outcome()) {
            case DELIVERED -> DeliveryResult.delivered(submit.externalId(), submit.receiptUrl());
            case REJECTED -> DeliveryResult.failed(submit.error());
            case UNKNOWN -> DeliveryResult.unknown(submit.error());
        };
    }
}
