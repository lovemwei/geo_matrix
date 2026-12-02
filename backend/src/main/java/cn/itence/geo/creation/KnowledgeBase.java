package cn.itence.geo.creation;

import java.time.Instant;

/** 企业知识库：项目内名称唯一，至多一个默认库。 */
public record KnowledgeBase(
        String id,
        String tenantId,
        String projectId,
        String name,
        boolean isDefault,
        int currentVersion,
        String status,
        String createdBy,
        Instant createdAt,
        Instant updatedAt) {
}
