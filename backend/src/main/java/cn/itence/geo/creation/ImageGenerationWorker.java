package cn.itence.geo.creation;

import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 图片生成 Worker：只在 worker profile 启用，按固定间隔认领任务。
 * 认领用 FOR UPDATE SKIP LOCKED，多个 Worker 不会抢到同一条。
 */
@Component
@Profile("worker")
public class ImageGenerationWorker {

    private final ImageGenerationProcessor processor;

    public ImageGenerationWorker(ImageGenerationProcessor processor) {
        this.processor = processor;
    }

    @Scheduled(fixedDelayString = "${geo.image.poll-interval-ms:2000}",
            initialDelayString = "${geo.image.initial-delay-ms:3000}")
    public void tick() {
        for (int i = 0; i < 5; i++) {
            var job = processor.claim();
            if (job.isEmpty()) {
                return;
            }
            processor.process(job.get());
        }
    }
}
