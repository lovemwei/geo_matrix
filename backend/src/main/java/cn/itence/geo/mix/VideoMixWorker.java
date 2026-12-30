package cn.itence.geo.mix;

import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 快速成片 Worker：只在 worker profile 运行。一次合成要解码多段素材并编码整条片子，
 * 单轮只认领 1 条，避免把线程与内存压满。
 */
@Component
@Profile("worker")
public class VideoMixWorker {

    private final VideoMixTaskProcessor processor;

    public VideoMixWorker(VideoMixTaskProcessor processor) {
        this.processor = processor;
    }

    @Scheduled(fixedDelayString = "${geo.video.poll-interval-ms:3000}",
            initialDelayString = "${geo.video.initial-delay-ms:5000}")
    public void tick() {
        processor.claim().ifPresent(processor::process);
    }
}
