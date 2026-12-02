package cn.itence.geo.publishing;

/** 发布通道端口：本地用替身实现，接真实平台时替换实现即可。 */
public interface PublishGateway {

    record DeliveryRequest(String itemId, String channelAccountId, String channel, String accountIdentifier,
                           String contentType, String draftTitle, String description) {
    }

    record DeliveryResult(boolean success, String externalId, String receiptUrl, String receiptNote, String error) {
        public static DeliveryResult delivered(String externalId, String receiptUrl) {
            return new DeliveryResult(true, externalId, receiptUrl, null, null);
        }

        public static DeliveryResult failed(String error) {
            return new DeliveryResult(false, null, null, null, error);
        }
    }

    DeliveryResult deliver(DeliveryRequest request);
}
