package cn.itence.geo.media;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import io.minio.MinioClient;

/**
 * 启动时确保媒体桶存在（幂等）。开发环境免去手工建桶；运维环境可关闭并预建桶。
 */
@Component
@ConditionalOnProperty(name = "geo.storage.ensure-bucket", havingValue = "true", matchIfMissing = true)
public class MediaBucketInitializer implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(MediaBucketInitializer.class);

    private final S3MediaStorage storage;
    private final ObjectProvider<MinioClient> clients;

    public MediaBucketInitializer(S3MediaStorage storage, ObjectProvider<MinioClient> clients) {
        this.storage = storage;
        this.clients = clients;
    }

    @Override
    public void run(org.springframework.boot.ApplicationArguments args) {
        if (clients.getIfAvailable() == null) {
            log.info("对象存储未配置，跳过媒体桶检查");
            return;
        }
        try {
            storage.ensureBucket();
            log.info("媒体桶已就绪");
        } catch (RuntimeException ex) {
            // 存储暂不可用不应阻断 API 启动，就绪探针会持续反映状态
            log.warn("媒体桶检查失败：{}", ex.getMessage());
        }
    }
}
