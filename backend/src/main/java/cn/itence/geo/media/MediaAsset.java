package cn.itence.geo.media;

import java.time.Instant;

/** 素材记录。对象键在创建时固定，归档只改状态。 */
public record MediaAsset(
        String id,
        String tenantId,
        String projectId,
        String groupId,
        String source,
        String originalName,
        String objectKey,
        String contentType,
        long sizeBytes,
        Integer width,
        Integer height,
        Long durationMs,
        String checksum,
        String status,
        String createdBy,
        Instant createdAt,
        Instant updatedAt,
        Instant completedAt) {
}
