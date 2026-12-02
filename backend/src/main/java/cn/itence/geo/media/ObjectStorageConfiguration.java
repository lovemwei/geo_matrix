package cn.itence.geo.media;

import io.minio.BucketExistsArgs;
import io.minio.MinioClient;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class ObjectStorageConfiguration {
    @Bean
    @ConditionalOnProperty(name = {"GEO_S3_ACCESS_KEY", "GEO_S3_SECRET_KEY"})
    MinioClient objectStorageClient(@Value("${geo.storage.endpoint}") String endpoint,
                                  @Value("${GEO_S3_ACCESS_KEY}") String accessKey,
                                  @Value("${GEO_S3_SECRET_KEY}") String secretKey) {
        MinioClient client = MinioClient.builder()
                .endpoint(endpoint)
                .credentials(accessKey, secretKey)
                .build();
        client.setTimeout(2500, 2500, 2500);
        return client;
    }

    @Bean
    HealthIndicator objectStorageHealthIndicator(ObjectProvider<MinioClient> clients,
                                                @Value("${geo.storage.bucket}") String bucket) {
        return () -> {
            MinioClient client = clients.getIfAvailable();
            if (client == null) {
                return Health.outOfService().build();
            }
            try {
                boolean exists = client.bucketExists(BucketExistsArgs.builder().bucket(bucket).build());
                return exists ? Health.up().build() : Health.down().build();
            } catch (Exception ex) {
                return Health.down().build();
            }
        };
    }
}
