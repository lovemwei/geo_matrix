package cn.itence.geo.agent;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;

/**
 * 智能体目录项（复刻方案「提示词与智能体」）：分类、系统提示词与常用资料。
 * 当前只保存与展示，不调用模型；聊天能力等有可用模型与权限后再接。
 */
public record AgentDefinition(String id, String tenantId, String projectId, String name, String category,
                              String description, String systemPrompt, String knowledgeBaseIds, String status,
                              String createdBy, Instant createdAt, Instant updatedAt) {

    public List<String> knowledgeBaseIdList() {
        if (knowledgeBaseIds == null || knowledgeBaseIds.isBlank()) {
            return List.of();
        }
        return Arrays.stream(knowledgeBaseIds.split(","))
                .map(String::trim)
                .filter(item -> !item.isEmpty())
                .toList();
    }
}
