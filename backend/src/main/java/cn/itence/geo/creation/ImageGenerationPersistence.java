package cn.itence.geo.creation;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import cn.itence.geo.common.audit.AuditRecorder;
import cn.itence.geo.media.MediaGroup;
import cn.itence.geo.media.MediaRepository;
import cn.itence.geo.media.MediaService;

/**
 * 图片生成的事务边界：入库、按张结算、退回与状态推进在同一事务内完成。
 * 账务按「尝试」记账：本次尝试预占的张数记为 preCount，成功 saved 张结算，其余退回；
 * 重复完成同一尝试不会重复扣费（算粒流水按业务键幂等）。
 */
@Component
public class ImageGenerationPersistence {

    private final ImageGenerationRepository generations;
    private final MediaRepository media;
    private final MediaService mediaService;
    private final GrainService grain;
    private final GrainProperties prices;
    private final AuditRecorder audit;

    public ImageGenerationPersistence(ImageGenerationRepository generations, MediaRepository media,
                                      MediaService mediaService, GrainService grain, GrainProperties prices,
                                      AuditRecorder audit) {
        this.generations = generations;
        this.media = media;
        this.mediaService = mediaService;
        this.grain = grain;
        this.prices = prices;
        this.audit = audit;
    }

    /** 一张已上传到对象存储、等待入库的成品。 */
    public record SavedOutput(int number, String assetId, String originalName, String objectKey,
                              String contentType, long sizeBytes, int width, int height, String checksum) {
    }

    @Transactional
    public void finish(ImageGenerationJob job, ImageGeneration generation, int preCount,
                       List<SavedOutput> saved, int existingCount, int attemptNo) {
        String groupId = resolveGroup(job, generation);
        Instant now = Instant.now();
        for (SavedOutput item : saved) {
            media.insertGenerated(item.assetId(), job.tenantId(), job.projectId(), groupId, item.originalName(),
                    item.objectKey(), item.contentType(), item.sizeBytes(), item.width(), item.height(),
                    item.checksum(), generation.createdBy(), now, job.id(), item.number());
            media.findAsset(item.assetId()).ifPresent(asset ->
                    mediaService.queueDerivation(asset, generation.createdBy(), "DERIVE"));
        }
        long unit = prices.priceOf("IMAGE");
        String key = "igen:" + generation.id();
        grain.settle(job.tenantId(), key + ":settle:" + attemptNo, (long) saved.size() * unit,
                "image_generation", job.id());
        grain.release(job.tenantId(), key + ":release:" + attemptNo,
                (long) (preCount - saved.size()) * unit, "image_generation", job.id());
        int total = existingCount + saved.size();
        boolean complete = total >= job.requestedCount();
        generations.completeJob(job.id(), total, complete ? "SUCCEEDED" : "FAILED",
                complete ? null : "仅生成 " + total + "/" + job.requestedCount() + " 张");
        long settled = generation.settledGrain() + (long) saved.size() * unit;
        generations.updateGeneration(generation.id(), statusOf(total, job.requestedCount()), total, settled);
        audit.record(new AuditRecorder.AuditEntry(job.tenantId(), generation.createdBy(),
                "image.generation.finished", "image_generation", generation.id(), null,
                Map.of("succeeded", total, "requested", job.requestedCount(), "settled", settled,
                        "attempt", attemptNo)));
    }

    /** 失败时把本次尝试预占的算粒整笔退回，任务置失败等待人工补跑。 */
    @Transactional
    public void fail(ImageGenerationJob job, ImageGeneration generation, int preCount, String message) {
        long unit = prices.priceOf("IMAGE");
        grain.release(job.tenantId(), "igen:" + generation.id() + ":release:" + job.attempts(),
                (long) preCount * unit, "image_generation", job.id());
        String error = message == null || message.isBlank() ? "未知错误" : message;
        generations.completeJob(job.id(), job.succeededCount(), "FAILED", error);
        generations.updateGeneration(generation.id(), statusOf(job.succeededCount(), job.requestedCount()),
                job.succeededCount(), generation.settledGrain());
        audit.record(new AuditRecorder.AuditEntry(job.tenantId(), generation.createdBy(),
                "image.generation.failed", "image_generation", generation.id(), null,
                Map.of("attempt", job.attempts(), "succeeded", job.succeededCount(), "error", error)));
    }

    /** 未指定分组时按请求号自动建分组，产物与「AI 一键创作」一样可在素材库按来源追溯。 */
    private String resolveGroup(ImageGenerationJob job, ImageGeneration generation) {
        if (generation.groupId() != null) {
            return generation.groupId();
        }
        String name = "AI 图片-" + generation.id().substring(0, 8);
        return media.findGroupByName(job.projectId(), name)
                .map(MediaGroup::id)
                .orElseGet(() -> {
                    MediaGroup group = new MediaGroup(UUID.randomUUID().toString(), job.tenantId(),
                            job.projectId(), name, Instant.now());
                    media.insertGroup(group);
                    return group.id();
                });
    }

    private static String statusOf(int total, int requested) {
        if (total >= requested) {
            return "SUCCEEDED";
        }
        return total > 0 ? "PARTIAL" : "FAILED";
    }
}
