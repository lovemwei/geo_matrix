package cn.itence.geo.media;

import java.io.InputStream;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;

/**
 * 对象存储端口：上传、直传签名与对象校验。
 * 具体实现留在 S3 兼容适配器，业务代码不依赖客户端类型。
 */
public interface MediaStorage {

    record PresignedUpload(String url, String method, Map<String, String> headers, Instant expiresAt) {
    }

    record StoredObject(long size, String contentType, String checksum) {
    }

    PresignedUpload presignPut(String objectKey, String contentType, Duration ttl);

    /** 下载签名：派生预览与原件下载都走短期地址，不暴露桶权限。 */
    PresignedUpload presignGet(String objectKey, Duration ttl);

    /** 读取对象字节：图片派生在服务端本地处理，不依赖桶的跨域配置。 */
    byte[] read(String objectKey);

    InputStream openStream(String objectKey);

    StoredObject stat(String objectKey);

    void put(String objectKey, String contentType, long size, InputStream content);

    void delete(String objectKey);
}
