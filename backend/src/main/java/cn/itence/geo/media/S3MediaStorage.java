package cn.itence.geo.media;

import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import cn.itence.geo.common.error.BusinessException;
import cn.itence.geo.common.error.ErrorCode;
import io.minio.GetObjectArgs;
import io.minio.GetPresignedObjectUrlArgs;
import io.minio.MakeBucketArgs;
import io.minio.MinioClient;
import io.minio.PutObjectArgs;
import io.minio.RemoveObjectArgs;
import io.minio.StatObjectArgs;
import io.minio.StatObjectResponse;
import io.minio.errors.ErrorResponseException;
import io.minio.http.Method;

/** S3 兼容存储适配器（开发期为本机 SeaweedFS，生产可换任意 S3 服务）。 */
@Component
public class S3MediaStorage implements MediaStorage {

    private final ObjectProvider<MinioClient> clients;
    private final String bucket;

    public S3MediaStorage(ObjectProvider<MinioClient> clients, @Value("${geo.storage.bucket}") String bucket) {
        this.clients = clients;
        this.bucket = bucket;
    }

    @Override
    public PresignedUpload presignPut(String objectKey, String contentType, Duration ttl) {
        int minutes = (int) Math.max(1, ttl.toMinutes());
        try {
            String url = client().getPresignedObjectUrl(GetPresignedObjectUrlArgs.builder()
                    .method(Method.PUT)
                    .bucket(bucket)
                    .object(objectKey)
                    .expiry(minutes, TimeUnit.MINUTES)
                    .build());
            return new PresignedUpload(url, "PUT", Map.of("Content-Type", contentType),
                    Instant.now().plus(ttl));
        } catch (Exception ex) {
            throw storageFailure(ex);
        }
    }

    @Override
    public PresignedUpload presignGet(String objectKey, Duration ttl) {
        int minutes = (int) Math.max(1, ttl.toMinutes());
        try {
            String url = client().getPresignedObjectUrl(GetPresignedObjectUrlArgs.builder()
                    .method(Method.GET)
                    .bucket(bucket)
                    .object(objectKey)
                    .expiry(minutes, TimeUnit.MINUTES)
                    .build());
            return new PresignedUpload(url, "GET", Map.of(), Instant.now().plus(ttl));
        } catch (Exception ex) {
            throw storageFailure(ex);
        }
    }

    @Override
    public byte[] read(String objectKey) {
        try (InputStream stream = openStream(objectKey)) {
            return stream.readAllBytes();
        } catch (IOException ex) {
            throw storageFailure(ex);
        }
    }

    @Override
    public InputStream openStream(String objectKey) {
        MinioClient minio = client();
        try {
            return minio.getObject(GetObjectArgs.builder().bucket(bucket).object(objectKey).build());
        } catch (ErrorResponseException notFound) {
            if ("NoSuchKey".equals(notFound.errorResponse().code())) {
                throw new BusinessException(ErrorCode.VALIDATION_FAILED, "对象不存在", "素材文件可能已被清理");
            }
            throw storageFailure(notFound);
        } catch (Exception ex) {
            throw storageFailure(ex);
        }
    }

    @Override
    public StoredObject stat(String objectKey) {
        try {
            StatObjectResponse stat = client().statObject(StatObjectArgs.builder()
                    .bucket(bucket).object(objectKey).build());
            String checksum = stat.etag() == null ? null : stat.etag().replace("\"", "");
            return new StoredObject(stat.size(), stat.contentType(), checksum);
        } catch (io.minio.errors.ErrorResponseException notFound) {
            // 对象不存在是客户端问题（未完成上传），不是存储故障
            if ("NoSuchKey".equals(notFound.errorResponse().code())) {
                throw new BusinessException(ErrorCode.VALIDATION_FAILED, "对象尚未上传或已被清理",
                        "请先完成直传，再调用完成校验");
            }
            throw storageFailure(notFound);
        } catch (Exception ex) {
            throw storageFailure(ex);
        }
    }

    @Override
    public void put(String objectKey, String contentType, long size, InputStream content) {
        try {
            client().putObject(PutObjectArgs.builder()
                    .bucket(bucket)
                    .object(objectKey)
                    .contentType(contentType)
                    .stream(content, size, -1)
                    .build());
        } catch (Exception ex) {
            throw storageFailure(ex);
        }
    }

    @Override
    public void delete(String objectKey) {
        try {
            client().removeObject(RemoveObjectArgs.builder().bucket(bucket).object(objectKey).build());
        } catch (Exception ex) {
            throw storageFailure(ex);
        }
    }

    public void ensureBucket() {
        try {
            MinioClient minio = client();
            if (!minio.bucketExists(io.minio.BucketExistsArgs.builder().bucket(bucket).build())) {
                minio.makeBucket(MakeBucketArgs.builder().bucket(bucket).build());
            }
        } catch (Exception ex) {
            throw storageFailure(ex);
        }
    }

    private MinioClient client() {
        MinioClient minio = clients.getIfAvailable();
        if (minio == null) {
            throw new BusinessException(ErrorCode.MEDIA_STORAGE_UNAVAILABLE, "对象存储未配置",
                    "设置 GEO_S3_ENDPOINT、GEO_S3_ACCESS_KEY、GEO_S3_SECRET_KEY 后重启 API");
        }
        return minio;
    }

    private BusinessException storageFailure(Exception ex) {
        return new BusinessException(ErrorCode.MEDIA_STORAGE_UNAVAILABLE, "对象存储操作失败",
                ex.getClass().getSimpleName());
    }
}
