package cn.itence.geo.media;

import java.time.Instant;

/** 素材处理队列任务：入库派生或人工重算，由 Worker 用租约认领。 */
public record MediaProcessingJob(String id, String tenantId, String projectId, String assetId, String kind,
                                 String status, int attempts, Instant availableAt, Instant claimedAt,
                                 Instant leaseExpiresAt, String lastError, String createdBy,
                                 Instant createdAt, Instant updatedAt) {
}
