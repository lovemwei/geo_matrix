package cn.itence.geo.channel;

import java.time.Instant;
import java.util.List;

/** 账号分组：成员按版本控制，更新需提交当前版本。 */
public record AccountGroup(String id, String tenantId, String projectId, String name, int version,
                           Instant createdAt, Instant updatedAt, List<String> accountIds) {
}
