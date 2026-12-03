package cn.itence.geo.channel;

import java.time.Instant;

/** 渠道账号：授权状态、发布开关与额度分别建模，人工登记与官方授权共用一条记录。 */
public record ChannelAccount(String id, String tenantId, String projectId, String channel,
                             String accountIdentifier, String displayName, String homeUrl, String source,
                             String authStatus, boolean publishEnabled, int dailyLimit, Instant lastSyncAt,
                             String status, String authTokenRef, Instant authExpiresAt, String authProvider,
                             String createdBy, Instant createdAt, Instant updatedAt) {
}
