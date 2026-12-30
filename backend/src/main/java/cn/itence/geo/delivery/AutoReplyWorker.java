package cn.itence.geo.delivery;

import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 自动回复 Worker：只在 worker profile 运行，定期把未处理的新私信按规则回一轮。
 * 与人工回复共用 replied_at 字段，人工先回过的消息不会再被自动回复。
 */
@Component
@Profile("worker")
public class AutoReplyWorker {

    private final AutoReplyProcessor processor;

    public AutoReplyWorker(AutoReplyProcessor processor) {
        this.processor = processor;
    }

    @Scheduled(fixedDelayString = "${geo.delivery.auto-reply.poll-interval-ms:5000}",
            initialDelayString = "${geo.delivery.auto-reply.initial-delay-ms:8000}")
    public void tick() {
        processor.processBatch(20);
    }
}
