package cn.itence.geo.creation;

import java.time.Instant;

/** 创作子任务：四类独立推进，成功后按实际入库数量结算。 */
public record CreationJob(String id, String requestId, String tenantId, String projectId, String type,
                          int requestedCount, int succeededCount, String status, long estimatedGrain,
                          long settledGrain, int attempts, String lastError, Instant createdAt,
                          Instant updatedAt) {
}
