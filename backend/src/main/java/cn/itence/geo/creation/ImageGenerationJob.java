package cn.itence.geo.creation;

import java.time.Instant;

/** 图片生成任务：一个请求一条，按缺失序号补齐；租约过期可被其他 Worker 收回。 */
public record ImageGenerationJob(String id, String generationId, String tenantId, String projectId,
                                 int requestedCount, int succeededCount, String status, int attempts,
                                 Instant availableAt, Instant leaseUntil, String lastError,
                                 Instant createdAt, Instant updatedAt) {
}
