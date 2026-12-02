package cn.itence.geo.publishing;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 发布执行器：只在 worker profile 运行，定时认领到点发布项并逐条执行。
 * 认领与执行分开事务：认领先落 RUNNING，避免同一项被两个 Worker 同时处理。
 */
@Component
@Profile("worker")
public class PublishExecutor {

    private static final Logger log = LoggerFactory.getLogger(PublishExecutor.class);
    private static final int BATCH = 10;

    private final PublishExecutionService service;

    public PublishExecutor(PublishExecutionService service) {
        this.service = service;
    }

    @Scheduled(fixedDelayString = "${geo.publish.poll-interval-ms:2000}",
            initialDelayString = "${geo.publish.initial-delay-ms:4000}")
    public void tick() {
        try {
            List<PreviewRepository.ClaimedItem> claimed = service.claimBatch(BATCH);
            for (PreviewRepository.ClaimedItem item : claimed) {
                service.execute(item);
            }
            if (!claimed.isEmpty()) {
                log.info("发布执行：本轮处理 {} 条", claimed.size());
            }
        } catch (RuntimeException ex) {
            log.error("发布执行轮询失败", ex);
        }
    }
}
