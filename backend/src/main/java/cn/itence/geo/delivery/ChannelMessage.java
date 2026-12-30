package cn.itence.geo.delivery;

import java.time.Instant;

/** 私信消息：读与回复是两项独立能力，一条消息只做一次自动回复。 */
public record ChannelMessage(String id, String tenantId, String projectId, String accountId, String channel,
                             String conversationId, String externalMessageId, String direction, String senderName,
                             String content, Instant sentAt, Instant readAt, Instant repliedAt, Instant createdAt) {
}
