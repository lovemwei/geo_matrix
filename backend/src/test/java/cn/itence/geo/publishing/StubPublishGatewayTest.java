package cn.itence.geo.publishing;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** 本地发布通道：正常返回凭证，缺标题时失败。 */
class StubPublishGatewayTest {

    private final StubPublishGateway gateway = new StubPublishGateway();

    @Test
    void deliversWithReceipt() {
        PublishGateway.DeliveryResult result = gateway.deliver(new PublishGateway.DeliveryRequest(
                "item-1", "acc-1", "DOUYIN", "douyin_1", "IMAGE_POST", "标题", "描述"));
        assertThat(result.success()).isTrue();
        assertThat(result.externalId()).startsWith("stub-");
        assertThat(result.receiptUrl()).contains("acc-1");
    }

    @Test
    void failsWithoutTitle() {
        PublishGateway.DeliveryResult result = gateway.deliver(new PublishGateway.DeliveryRequest(
                "item-2", "acc-1", "DOUYIN", "douyin_1", "IMAGE_POST", "  ", "描述"));
        assertThat(result.success()).isFalse();
        assertThat(result.error()).contains("标题");
    }
}
