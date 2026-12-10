package cn.itence.geo.media;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 素材处理 Worker：只在 worker profile 启用，按固定间隔认领派生任务。
 * 认领与租约在 {@link MediaProcessingRepository#claim} 内原子完成，多实例不会抢同一项。
 */
@Component
@Profile("worker")
public class MediaProcessingWorker {

    private final MediaProcessingProcessor processor;
    private final int batchSize;

    public MediaProcessingWorker(MediaProcessingProcessor processor,
                                 @Value("${geo.media.processing.batch-size:5}") int batchSize) {
        this.processor = processor;
        this.batchSize = batchSize;
    }

    @Scheduled(fixedDelayString = "${geo.media.processing.poll-interval-ms:2000}",
            initialDelayString = "${geo.media.processing.initial-delay-ms:3000}")
    public void tick() {
        processor.processOnce(batchSize);
    }
}
