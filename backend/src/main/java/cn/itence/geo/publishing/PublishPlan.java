package cn.itence.geo.publishing;

import java.time.Instant;

/** 发布计划聚合根。当前阶段只写入草稿与版本。 */
public record PublishPlan(
        String id,
        String tenantId,
        String projectId,
        String name,
        String purpose,
        String contentType,
        String mode,
        String timezone,
        String status,
        int revision,
        String scheduleJson,
        String selectionJson,
        String createdBy,
        Instant createdAt,
        Instant updatedAt) {
}
