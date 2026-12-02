package cn.itence.geo.project;

import java.time.Instant;

public record TenantMember(String id, String tenantId, String username, String displayName,
                           String passwordHash, String role, String status, Instant createdAt) {
}
