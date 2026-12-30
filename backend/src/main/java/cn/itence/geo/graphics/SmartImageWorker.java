package cn.itence.geo.graphics;

import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 智能制图 Worker：只在 worker profile 启用，按固定间隔认领任务。
 * 一批评测含多次模型与渲染调用，单轮认领数比创作队列少，避免长时间占住线程。
 */
@Component
@Profile("worker")
public class SmartImageWorker {

    private final SmartImageTaskProcessor processor;

    public SmartImageWorker(SmartImageTaskProcessor processor) {
        this.processor = processor;
    }

    @Scheduled(fixedDelayString = "${geo.smart-image.poll-interval-ms:3000}",
            initialDelayString = "${geo.smart-image.initial-delay-ms:3000}")
    public void tick() {
        for (int i = 0; i < 3; i++) {
            var task = processor.claim();
            if (task.isEmpty()) {
                return;
            }
            processor.process(task.get());
        }
    }
}
