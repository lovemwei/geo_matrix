package cn.itence.geo.creation;

import java.time.Instant;

/** 资源分组：同项目同类型下名称唯一。 */
public record ResourceGroup(String id, String tenantId, String projectId, String kind, String name,
                            Instant createdAt) {
}
