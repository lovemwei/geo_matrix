package cn.itence.geo.mix;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;

/**
 * 快速成片任务：标题 + 多镜头直拼 + 可选字幕。提交时冻结素材与规格，
 * 产物以（任务号，序号 1）唯一，补跑不重复入库。
 */
public record VideoMixTask(String id, String tenantId, String projectId, String title, String script,
                           boolean subtitleEnabled, int durationSeconds, String spec, String clipAssetIds,
                           String outputGroupId, String status, String outputAssetId, long estimatedGrain,
                           long reservedGrain, long settledGrain, int attempts, Instant availableAt,
                           Instant leaseUntil, String lastError, String createdBy, Instant createdAt,
                           Instant updatedAt) {

    public List<String> clipAssetIdList() {
        if (clipAssetIds == null || clipAssetIds.isBlank()) {
            return List.of();
        }
        return Arrays.stream(clipAssetIds.split(","))
                .map(String::trim)
                .filter(item -> !item.isEmpty())
                .toList();
    }
}
