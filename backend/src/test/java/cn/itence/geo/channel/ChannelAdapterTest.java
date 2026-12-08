package cn.itence.geo.channel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.junit.jupiter.api.Test;

import cn.itence.geo.common.error.BusinessException;

/** 渠道适配：替身行为、注册表选择与内容校验。 */
class ChannelAdapterTest {

    private final StubChannelAdapter stub = new StubChannelAdapter();

    @Test
    void stubDeclaresWildcardChannel() {
        assertThat(stub.channel()).isEqualTo(ChannelAdapter.WILDCARD_CHANNEL);
        assertThat(stub.provider()).isEqualTo("stub");
    }

    @Test
    void stubAuthorizesAndExchangesCode() {
        var request = new ChannelAdapter.AuthorizeRequest("acc-1", null, "state-1");
        var authorize = stub.authorize(request);
        assertThat(authorize.authorizeUrl()).contains("state-1");
        assertThat(authorize.state()).isEqualTo("state-1");

        var token = stub.exchangeCode(request, "code-1");
        assertThat(token.token()).startsWith("stub-token-");
        assertThat(token.expiresAt()).isAfter(java.time.Instant.now());
    }

    @Test
    void stubValidatesContent() {
        assertThat(stub.validateContent(new ChannelAdapter.ContentRequest("IMAGE_POST", "标题", "描述",
                List.of())).valid()).isTrue();
        assertThat(stub.validateContent(new ChannelAdapter.ContentRequest("IMAGE_POST", "  ", "描述",
                List.of())).issues()).contains("标题为空");
    }

    @Test
    void stubSubmitsWithFaultInjection() {
        assertThat(submit("i1", "acc", "标题", "token").outcome())
                .isEqualTo(ChannelAdapter.Outcome.DELIVERED);
        assertThat(submit("i2", "acc__reject", "标题", "token").outcome())
                .isEqualTo(ChannelAdapter.Outcome.REJECTED);
        assertThat(submit("i3", "acc__unknown", "标题", "token").outcome())
                .isEqualTo(ChannelAdapter.Outcome.UNKNOWN);
        assertThat(submit("i4", "acc", "", "token").outcome())
                .isEqualTo(ChannelAdapter.Outcome.REJECTED);
    }

    @Test
    void registryPrefersExactAdapterOverWildcardStub() {
        var douyin = new DouyinChannelAdapter();
        var registry = new ChannelAdapterRegistry(List.of(douyin, stub));
        assertThat(registry.forChannel("DOUYIN")).isSameAs(douyin);
        assertThat(registry.forChannel("XIAOHONGSHU")).isSameAs(stub);
    }

    @Test
    void registryRejectsUncoveredChannelWithoutStub() {
        var registry = new ChannelAdapterRegistry(List.of(new DouyinChannelAdapter()));
        assertThatThrownBy(() -> registry.forChannel("XIAOHONGSHU"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("无适配实现");
    }

    @Test
    void registryRejectsWhenNoAdapter() {
        var registry = new ChannelAdapterRegistry(List.of());
        assertThatThrownBy(() -> registry.forChannel("DOUYIN"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("无适配实现");
    }

    private ChannelAdapter.SubmitResult submit(String itemId, String accountIdentifier, String title,
                                               String accessToken) {
        return stub.submit(new ChannelAdapter.SubmitRequest(itemId, accountIdentifier, "DOUYIN", "IMAGE_POST",
                title, "描述", "biz", accessToken, null));
    }
}
