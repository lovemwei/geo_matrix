package cn.itence.geo.publishing;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** 本地发布通道：正常返回凭证，缺标题或注入故障时返回对应结果。 */
class StubPublishGatewayTest {

    private final StubPublishGateway gateway = new StubPublishGateway();

    private PublishGateway.DeliveryRequest request(String identifier) {
        return new PublishGateway.DeliveryRequest("item-1", "acc-1", "DOUYIN", identifier, "IMAGE_POST",
                "标题", "描述", "biz-1");
    }

    @Test
    void deliversWithReceipt() {
        PublishGateway.DeliveryResult result = gateway.deliver(request("douyin_1"));
        assertThat(result.success()).isTrue();
        assertThat(result.externalId()).startsWith("stub-");
        assertThat(result.receiptUrl()).contains("acc-1");
    }

    @Test
    void failsWithoutTitle() {
        PublishGateway.DeliveryResult result = gateway.deliver(new PublishGateway.DeliveryRequest(
                "item-2", "acc-1", "DOUYIN", "douyin_1", "IMAGE_POST", "  ", "描述", "biz-2"));
        assertThat(result.success()).isFalse();
        assertThat(result.outcome()).isEqualTo(PublishGateway.Outcome.REJECTED);
        assertThat(result.error()).contains("标题");
    }

    @Test
    void injectedRejectionIsRejected() {
        PublishGateway.DeliveryResult result = gateway.deliver(request("acc__reject"));
        assertThat(result.success()).isFalse();
        assertThat(result.outcome()).isEqualTo(PublishGateway.Outcome.REJECTED);
        assertThat(result.error()).contains("拒绝");
    }

    @Test
    void injectedUnknownIsUnknown() {
        PublishGateway.DeliveryResult result = gateway.deliver(request("acc__unknown"));
        assertThat(result.success()).isFalse();
        assertThat(result.outcome()).isEqualTo(PublishGateway.Outcome.UNKNOWN);
        assertThat(result.error()).contains("回执");
    }
}
