package cn.itence.geo.creation;

import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 创作 Worker：只在 worker profile 启用，按固定间隔认领子任务。
 * 并发安全由 claimNextJob 的 FOR UPDATE SKIP LOCKED 保证，多个 Worker 不会抢同一项。
 */
@Component
@Profile("worker")
public class CreationWorker {

    private final CreationProcessor processor;

    public CreationWorker(CreationProcessor processor) {
        this.processor = processor;
    }

    @Scheduled(fixedDelayString = "${geo.creation.poll-interval-ms:2000}",
            initialDelayString = "${geo.creation.initial-delay-ms:3000}")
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
