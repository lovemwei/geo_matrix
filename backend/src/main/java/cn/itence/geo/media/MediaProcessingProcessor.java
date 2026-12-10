package cn.itence.geo.media;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import cn.itence.geo.common.audit.AuditRecorder;

/**
 * 素材处理：认领队列任务后生成缩略图、压缩版或视频封面帧（设计文档 §5、§7）。
 * 派生在事务外执行，结果写派生行；对象存储不可用等异常按次数退避重试，超过上限置失败并可再次提交。
 */
@Component
public class MediaProcessingProcessor {

    private static final Logger log = LoggerFactory.getLogger(MediaProcessingProcessor.class);

    private final MediaProcessingRepository jobs;
    private final MediaRepository media;
    private final MediaDerivation derivation;
    private final AuditRecorder audit;
    private final Duration lease;
    private final int maxAttempts;
    private final Duration retryBackoff;

    public MediaProcessingProcessor(MediaProcessingRepository jobs, MediaRepository media,
                                    MediaDerivation derivation, AuditRecorder audit,
                                    @Value("${geo.media.processing.lease-seconds:120}") int leaseSeconds,
                                    @Value("${geo.media.processing.max-attempts:3}") int maxAttempts,
                                    @Value("${geo.media.processing.retry-backoff-seconds:60}") int retryBackoffSeconds) {
        this.jobs = jobs;
        this.media = media;
        this.derivation = derivation;
        this.audit = audit;
        this.lease = Duration.ofSeconds(leaseSeconds);
        this.maxAttempts = maxAttempts;
        this.retryBackoff = Duration.ofSeconds(retryBackoffSeconds);
    }

    /** 认领并处理一批任务，返回本次认领数量；没有可处理任务时返回 0。 */
    public int processOnce(int limit) {
        List<MediaProcessingJob> claimed = jobs.claim(Math.max(limit, 1), lease, maxAttempts, Instant.now());
        for (MediaProcessingJob job : claimed) {
            process(job);
        }
        return claimed.size();
    }

    void process(MediaProcessingJob job) {
        try {
            // 批量认领时后面的任务可能排队很久，处理前先按本次认领续租一次
            if (!jobs.extendLease(job.id(), job.attempts(), lease, Instant.now())) {
                log.warn("任务已被重新认领，跳过本次处理 job={} attempts={}", job.id(), job.attempts());
                return;
            }
            MediaAsset asset = media.findAsset(job.assetId())
                    .orElseThrow(() -> new IllegalStateException("素材不存在: " + job.assetId()));
            if (!"READY".equals(asset.status()) && !"ARCHIVED".equals(asset.status())) {
                throw new IllegalStateException("素材状态不可派生: " + asset.status());
            }
            derivation.derive(asset);
            if (!jobs.complete(job.id(), job.attempts(), Instant.now())) {
                log.warn("任务已被重新认领，跳过本次完成写入 job={} attempts={}", job.id(), job.attempts());
                return;
            }
            audit.record(new AuditRecorder.AuditEntry(job.tenantId(), null, "media.variants.processed",
                    "media_asset", asset.id(), null,
                    Map.of("jobId", job.id(), "kind", job.kind(), "attempts", job.attempts())));
        } catch (RuntimeException ex) {
            String error = MediaDerivation.cropError(ex.getMessage());
            log.warn("素材派生失败 job={} asset={} attempts={}: {}", job.id(), job.assetId(), job.attempts(),
                    ex.getMessage());
            if (!jobs.fail(job, error, maxAttempts, retryBackoff, Instant.now())) {
                log.warn("任务已被重新认领，跳过本次失败写入 job={} attempts={}", job.id(), job.attempts());
                return;
            }
            audit.record(new AuditRecorder.AuditEntry(job.tenantId(), null, "media.variants.failed",
                    "media_asset", job.assetId(), null,
                    Map.of("jobId", job.id(), "attempts", job.attempts(), "error", error == null ? "" : error)));
        }
    }
}
