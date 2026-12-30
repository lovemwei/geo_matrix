package cn.itence.geo.mix;

import java.time.Instant;
import java.util.Map;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import cn.itence.geo.common.audit.AuditRecorder;
import cn.itence.geo.common.error.BusinessException;
import cn.itence.geo.common.error.ErrorCode;
import cn.itence.geo.creation.GrainProperties;
import cn.itence.geo.creation.GrainService;
import cn.itence.geo.media.MediaAsset;
import cn.itence.geo.media.MediaRepository;
import cn.itence.geo.media.MediaService;

/**
 * 快速成片的事务边界：产物入库、派生排队、结算与状态推进。
 * 每次尝试按尝试序号结算一次，重复完成同一尝试不会重复扣费。
 */
@Component
public class VideoMixPersistence {

    private final VideoMixTaskRepository tasks;
    private final MediaRepository media;
    private final MediaService mediaService;
    private final GrainService grain;
    private final GrainProperties prices;
    private final AuditRecorder audit;

    public VideoMixPersistence(VideoMixTaskRepository tasks, MediaRepository media, MediaService mediaService,
                               GrainService grain, GrainProperties prices, AuditRecorder audit) {
        this.tasks = tasks;
        this.media = media;
        this.mediaService = mediaService;
        this.grain = grain;
        this.prices = prices;
        this.audit = audit;
    }

    @Transactional
    public void finish(VideoMixTask task, VideoComposer.Composed composed, String assetId, String objectKey,
                       String fileName, String checksum, int attempt) {
        media.insertGeneratedAsset(assetId, task.tenantId(), task.projectId(), task.outputGroupId(), "MIX",
                fileName, objectKey, composed.contentType(), composed.bytes().length, composed.width(),
                composed.height(), checksum, task.createdBy(), Instant.now(), task.id(), 1);
        MediaAsset asset = media.findAsset(assetId)
                .orElseThrow(() -> new BusinessException(ErrorCode.INTERNAL_ERROR, "产物入库失败"));
        // 视频派生会抽封面帧，素材库与成片页都靠它显示预览
        mediaService.queueDerivation(asset, task.createdBy(), "DERIVE");
        long cost = prices.priceOf("MIX");
        grain.settle(task.tenantId(), "mix:" + task.id() + ":settle:" + attempt, cost,
                "video_mix_task", task.id());
        tasks.complete(task.id(), "SUCCEEDED", assetId, task.settledGrain() + cost, null);
        audit.record(new AuditRecorder.AuditEntry(task.tenantId(), task.createdBy(), "video.mix.finished",
                "video_mix_task", task.id(), null, Map.of("assetId", assetId, "durationMs", composed.durationMs(),
                        "attempt", attempt)));
    }

    /** 上一轮已入库但状态没推进（例如入库后进程中断）：只补状态与账务，不重复入库。 */
    @Transactional
    public void finishExisting(VideoMixTask task, String assetId, int attempt) {
        long cost = prices.priceOf("MIX");
        grain.settle(task.tenantId(), "mix:" + task.id() + ":settle:" + attempt, cost,
                "video_mix_task", task.id());
        tasks.complete(task.id(), "SUCCEEDED", assetId, task.settledGrain() + cost, null);
        audit.record(new AuditRecorder.AuditEntry(task.tenantId(), task.createdBy(), "video.mix.recovered",
                "video_mix_task", task.id(), null, Map.of("assetId", assetId, "attempt", attempt)));
    }

    @Transactional
    public void fail(VideoMixTask task, int attempt, String message) {
        long cost = prices.priceOf("MIX");
        grain.release(task.tenantId(), "mix:" + task.id() + ":release:" + attempt, cost,
                "video_mix_task", task.id());
        String error = message == null || message.isBlank() ? "未知错误" : message;
        tasks.complete(task.id(), "FAILED", task.outputAssetId(), task.settledGrain(), error);
        audit.record(new AuditRecorder.AuditEntry(task.tenantId(), task.createdBy(), "video.mix.failed",
                "video_mix_task", task.id(), null, Map.of("attempt", attempt, "error", error)));
    }
}
