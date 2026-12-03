package cn.itence.geo.channel;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import cn.itence.geo.common.error.BusinessException;
import cn.itence.geo.common.error.ErrorCode;

/**
 * 渠道适配器注册表：按渠道选择适配实现。
 * 只有显式声明通配（{@link ChannelAdapter#WILDCARD_CHANNEL}）的本地替身才会兜底；
 * 真实适配未覆盖的渠道直接失败，避免把真实渠道静默交给替身并返回假回执。
 */
@Component
public class ChannelAdapterRegistry {

    private static final Logger log = LoggerFactory.getLogger(ChannelAdapterRegistry.class);

    private final List<ChannelAdapter> adapters;

    public ChannelAdapterRegistry(List<ChannelAdapter> adapters) {
        this.adapters = adapters;
        adapters.stream()
                .filter(adapter -> ChannelAdapter.WILDCARD_CHANNEL.equals(adapter.channel()))
                .findFirst()
                .ifPresent(stub -> log.warn("渠道适配使用本地替身 provider={}：提交不会触达真实平台，回执为本地构造",
                        stub.provider()));
    }

    /** 先按渠道精确匹配，未命中再回落到通配替身；两者都没有则明确失败。 */
    public ChannelAdapter forChannel(String channel) {
        return adapters.stream()
                .filter(adapter -> channel != null && channel.equals(adapter.channel()))
                .findFirst()
                .or(() -> adapters.stream()
                        .filter(adapter -> ChannelAdapter.WILDCARD_CHANNEL.equals(adapter.channel()))
                        .findFirst())
                .orElseThrow(() -> new BusinessException(ErrorCode.CHANNEL_NOT_CONFIGURED,
                        "渠道 " + channel + " 无适配实现"));
    }
}
