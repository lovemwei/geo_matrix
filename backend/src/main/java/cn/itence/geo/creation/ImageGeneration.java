package cn.itence.geo.creation;

import java.time.Instant;
import java.util.List;

/**
 * AI 图片创作请求：提示词、规格、张数与参考图；算粒在提交时按张预占。
 * 与创作请求的区别是不依赖知识库与提示词版本，可以单独做文生图/图生图。
 */
public record ImageGeneration(String id, String tenantId, String projectId, String prompt, String negativePrompt,
                              String spec, String mode, int imageCount, String groupId,
                              List<String> referenceAssetIds, String status, int succeededCount,
                              long estimatedGrain, long reservedGrain, long settledGrain, String createdBy,
                              Instant createdAt, Instant updatedAt) {

    static final List<String> MODES = List.of("TEXT2IMG", "IMG2IMG");
}
