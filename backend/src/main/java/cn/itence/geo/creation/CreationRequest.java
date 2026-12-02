package cn.itence.geo.creation;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/** 创作请求：冻结知识库版本、业务词、区域与各类数量，保存费用估算与结算结果。 */
public record CreationRequest(String id, String tenantId, String projectId, String knowledgeBaseId,
                              int knowledgeVersion, String businessWords, String regionMode, String city,
                              String brandName, int titleCount, int topicCount, int descriptionCount,
                              int imageCount, int descriptionLength, String imageSpec, String status,
                              long estimatedGrain, long reservedGrain, long settledGrain, String createdBy,
                              Instant createdAt, Instant updatedAt, Map<String, PromptRef> promptVersions) {

    static final List<String> PROMPT_TYPES = List.of("TITLE", "TOPIC", "DESCRIPTION", "IMAGE", "CONTEXT");

    public record PromptRef(String templateId, int version) {
    }
}
