package cn.itence.geo.publishing;

import java.time.Instant;

/**
 * 发布通道端口：本地用替身实现，接真实平台时替换实现即可。
 * 结果分三态：已交付（平台接收）、明确拒绝（可判定未发布）、结果未知（可能已发出，转待确认）。
 */
public interface PublishGateway {

    enum Outcome {
        /** 平台已接收，可进入已提交或已发布。 */
        DELIVERED,
        /** 平台明确未接收，可重试。 */
        REJECTED,
        /** 调用已发出但结果不明，禁止自动重发。 */
        UNKNOWN
    }

    record DeliveryRequest(String itemId, String channelAccountId, String channel, String accountIdentifier,
                           String contentType, String draftTitle, String description, String businessKey) {
    }

    record DeliveryResult(Outcome outcome, String externalId, String receiptUrl, String receiptNote, String error,
                          Instant publishedAt) {

        public static DeliveryResult delivered(String externalId, String receiptUrl) {
            return new DeliveryResult(Outcome.DELIVERED, externalId, receiptUrl, null, null, null);
        }

        public static DeliveryResult failed(String error) {
            return rejected(error);
        }

        public static DeliveryResult rejected(String error) {
            return new DeliveryResult(Outcome.REJECTED, null, null, null, error, null);
        }

        public static DeliveryResult unknown(String error) {
            return new DeliveryResult(Outcome.UNKNOWN, null, null, null, error, null);
        }

        public boolean success() {
            return outcome == Outcome.DELIVERED;
        }
    }

    DeliveryResult deliver(DeliveryRequest request);
}
