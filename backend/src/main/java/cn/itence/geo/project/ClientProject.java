package cn.itence.geo.project;

import java.time.Instant;

public record ClientProject(String id, String tenantId, String name, String displayName,
                            String status, Instant createdAt, Instant updatedAt) {
}
