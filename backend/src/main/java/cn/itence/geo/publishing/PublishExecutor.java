package cn.itence.geo.publishing;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 发布执行器：只在 worker profile 运行，定时认领到点发布项并逐条执行，
 * 同时扫描过期租约、超时未归的发送项与到点的等待重试项。
 * 认领与执行分开事务：认领先写入租约，避免同一项被两个 Worker 同时处理。
 */
@Component
@Profile("worker")
public class PublishExecutor {

    private static final Logger log = LoggerFactory.getLogger(PublishExecutor.class);
    private static final int BATCH = 10;

    private final PublishExecutionService service;
    private final ChannelEventReplayService replay;

    public PublishExecutor(PublishExecutionService service, ChannelEventReplayService replay) {
        this.service = service;
        this.replay = replay;
    }

    @Scheduled(fixedDelayString = "${geo.publish.poll-interval-ms:2000}",
            initialDelayString = "${geo.publish.initial-delay-ms:4000}")
    public void tick() {
        try {
            service.releaseExpiredLeases();
            int nativeSubmitted = service.submitNativeBatch(null);
            List<PreviewRepository.ClaimedItem> claimed = service.claimBatch(BATCH);
            for (PreviewRepository.ClaimedItem item : claimed) {
                service.execute(item);
            }
            int nativeQueried = service.queryNativeResults(null);
            if (!claimed.isEmpty() || nativeSubmitted > 0 || nativeQueried > 0) {
                log.info("发布执行：本地处理 {} 条，原生提交 {} 条，原生查询 {} 条",
                        claimed.size(), nativeSubmitted, nativeQueried);
            }
        } catch (RuntimeException ex) {
            log.error("发布执行轮询失败", ex);
        }
    }

    @Scheduled(fixedDelayString = "${geo.publish.recover-interval-ms:15000}",
            initialDelayString = "${geo.publish.recover-initial-delay-ms:10000}")
    public void recover() {
        try {
            int handled = service.recoverExpired();
            int replayed = replay.replay(null, 100);
            int canceled = service.cancelNativeForStoppedPlans();
            if (handled > 0 || replayed > 0 || canceled > 0) {
                log.info("发布恢复：租约与重试处理 {} 项，事件重放 {} 条，撤销平台排期 {} 项",
                        handled, replayed, canceled);
            }
        } catch (RuntimeException ex) {
            log.error("发布恢复扫描失败", ex);
        }
    }
}
