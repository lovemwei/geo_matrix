package cn.itence.geo.creation;

import java.time.Instant;

/** 文本资源：标题、话题、关键词、描述；AI 产物与手工录入共用一张表。 */
public record TextResource(String id, String tenantId, String projectId, String groupId, String kind,
                           String content, String source, String creationJobId, Integer outputNo,
                           String status, String createdBy, Instant createdAt, Instant updatedAt) {
}
