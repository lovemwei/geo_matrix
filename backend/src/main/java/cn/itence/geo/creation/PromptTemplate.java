package cn.itence.geo.creation;

import java.time.Instant;
import java.util.List;

/** 提示词模板：SYSTEM 只读系统模板；PROJECT 归属客户项目的可维护模板。 */
public record PromptTemplate(
        String id,
        String scope,
        String tenantId,
        String projectId,
        String name,
        String type,
        String channel,
        String description,
        int currentVersion,
        String status,
        Instant createdAt,
        Instant updatedAt,
        String body,
        List<String> variables) {
}
