package cn.itence.geo.channel;

import java.time.Instant;
import java.util.List;

import cn.itence.geo.common.error.BusinessException;
import cn.itence.geo.common.error.ErrorCode;

/**
 * 渠道适配统一接口（设计文档 §11）：授权、内容校验、提交、结果查询、回调解析与可选取消。
 * 按平台与账号类型确定具体可用能力；本地替身与真实平台实现可替换。
 */
public interface ChannelAdapter {

    /** 通配渠道标识：仅本地替身使用，可匹配任意渠道；真实适配必须返回具体渠道标识。 */
    String WILDCARD_CHANNEL = "*";

    enum Outcome {
        /** 平台已接收。 */
        DELIVERED,
        /** 平台明确未接收，可重试。 */
        REJECTED,
        /** 调用已发出但结果不明，禁止自动重发。 */
        UNKNOWN
    }

    /** 适配的渠道标识。 */
    String channel();

    /** 适配实现标识，如 stub / douyin。 */
    String provider();

    record AuthorizeRequest(String accountIdentifier, String redirectUri, String state) {
    }

    record AuthorizeResult(String authorizeUrl, String state, String note) {
    }

    record TokenResult(String token, Instant expiresAt) {
    }

    record ContentRequest(String contentType, String title, String description, List<String> topics) {
    }

    record ContentCheck(boolean valid, List<String> issues, List<String> warnings) {
        public static ContentCheck ok() {
            return new ContentCheck(true, List.of(), List.of());
        }

        public static ContentCheck invalid(List<String> issues) {
            return new ContentCheck(false, issues, List.of());
        }
    }

    /** 提交请求：accessToken 由调用方从账号的加密引用解密后传入，真实平台必需，本地替身忽略。 */
    record SubmitRequest(String itemId, String accountIdentifier, String channel, String contentType,
                         String title, String description, String businessKey, String accessToken, Instant scheduledAt) {
    }

    record SubmitResult(Outcome outcome, String externalId, String receiptUrl, String platformPlanId,
                        String error) {
        public static SubmitResult delivered(String externalId, String receiptUrl, String platformPlanId) {
            return new SubmitResult(Outcome.DELIVERED, externalId, receiptUrl, platformPlanId, null);
        }

        public static SubmitResult rejected(String error) {
            return new SubmitResult(Outcome.REJECTED, null, null, null, error);
        }

        public static SubmitResult unknown(String error) {
            return new SubmitResult(Outcome.UNKNOWN, null, null, null, error);
        }
    }

    /**
     * 结果查询的独立状态：与提交三态不同，查询需要表达"平台已排期但尚未发布"。
     * PENDING 由调用方保持已提交状态并延后重查，不得据此改写发布项结果。
     */
    enum QueryOutcome {
        /** 平台已发布，返回作品标识。 */
        DELIVERED,
        /** 平台已接收排期或仍在处理中，稍后重查。 */
        PENDING,
        /** 平台明确未发布，可重试。 */
        REJECTED,
        /** 查询本身无法判定，转待确认。 */
        UNKNOWN
    }

    record QueryRequest(String externalId, String accountIdentifier, String channel) {
    }

    /** 查询结果：publishedAt 为平台回传的实际发布时间，缺失时由调用方按约定处理。 */
    record ResultQuery(QueryOutcome outcome, String externalId, String receiptUrl, Instant publishedAt,
                       String error) {
    }

    record Event(String eventId, String itemId, String result, String externalId, String receiptUrl,
                 String error, String note) {
    }

    record CancelRequest(String externalId, String accountIdentifier, String channel) {
    }

    record CancelResult(boolean canceled, String error) {
    }

    /** 发起授权，返回平台授权地址与状态。 */
    AuthorizeResult authorize(AuthorizeRequest request);

    /** 用授权码换取访问令牌与到期时间。 */
    TokenResult exchangeCode(AuthorizeRequest request, String code);

    /** 校验内容是否符合渠道规范，只返回问题与提示。 */
    ContentCheck validateContent(ContentRequest request);

    /** 提交发布。 */
    SubmitResult submit(SubmitRequest request);

    /** 查询提交结果，可重复调用。 */
    ResultQuery queryResult(QueryRequest request);

    /** 解析回调报文，返回可归并的事件。 */
    Event parseWebhook(String raw, String channel);

    /** 渠道能力位：私信的读取与回复分别建模，未开放的能力界面不展示入口。 */
    enum Capability {
        MESSAGE_READ,
        MESSAGE_REPLY
    }

    /** 当前适配是否具备该能力；默认不具备，真实适配需按平台权限显式声明。 */
    default boolean supports(Capability capability) {
        return false;
    }

    /** 同步私信的请求：cursor 为平台游标，首次为空。 */
    record MessageSyncRequest(String accountIdentifier, String channel, String cursor, int limit,
                              String accessToken) {
    }

    /** 平台侧消息：direction 取 IN / OUT，messageId 在同一账号内唯一。 */
    record RemoteMessage(String conversationId, String messageId, String senderName, String direction,
                         String content, Instant sentAt) {
    }

    record MessageSyncResult(List<RemoteMessage> messages, String nextCursor) {
    }

    record ReplyRequest(String conversationId, String accountIdentifier, String channel, String content,
                        String accessToken) {
    }

    record ReplyResult(boolean delivered, String messageId, String error) {
    }

    /** 读取私信：未开放能力时抛 CHANNEL_CAPABILITY_UNAVAILABLE，由接口层转 409。 */
    default MessageSyncResult fetchMessages(MessageSyncRequest request) {
        throw new BusinessException(ErrorCode.CHANNEL_CAPABILITY_UNAVAILABLE, "该渠道未开放私信读取能力");
    }

    /** 回复私信：未开放能力时抛 CHANNEL_CAPABILITY_UNAVAILABLE。 */
    default ReplyResult reply(ReplyRequest request) {
        throw new BusinessException(ErrorCode.CHANNEL_CAPABILITY_UNAVAILABLE, "该渠道未开放私信回复能力");
    }

    /** 是否支持取消。 */
    default boolean supportsCancel() {
        return false;
    }

    /** 取消已提交但未确认的提交，可选能力。 */
    default CancelResult cancel(CancelRequest request) {
        return new CancelResult(false, "该渠道未启用取消能力");
    }
}
