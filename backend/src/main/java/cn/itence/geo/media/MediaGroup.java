package cn.itence.geo.media;

import java.time.Instant;

/** 素材分组：同项目内名称唯一。 */
public record MediaGroup(String id, String tenantId, String projectId, String name, Instant createdAt) {
}
