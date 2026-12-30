package cn.itence.geo.graphics;

import java.time.Instant;
import java.util.List;

/**
 * 智能制图任务（设计文档 §7、R08）：按标题分类派生 GEO 短文，再套版本化模板批量出图。
 * 提交时冻结标题列表与模板，Worker 按序号补齐，补跑不会重复生成或重复扣费。
 */
public record SmartImageTask(String id, String tenantId, String projectId, String titleCategory,
                             List<String> titles, String knowledgeBaseId, String templateId, int articleLength,
                             int imageCount, String groupId, String status, int succeededCount,
                             long estimatedGrain, long reservedGrain, long settledGrain, int attempts,
                             Instant availableAt, Instant leaseUntil, String lastError, String createdBy,
                             Instant createdAt, Instant updatedAt) {
}
