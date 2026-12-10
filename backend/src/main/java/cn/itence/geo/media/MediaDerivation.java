package cn.itence.geo.media;

import java.io.ByteArrayInputStream;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.springframework.stereotype.Component;

/**
 * 素材派生的唯一实现：图片出缩略图与压缩版，视频抽封面帧（设计文档 §7）。
 * 入库派生与人工重算都走这里；执行放在 Worker，接口只负责排队。
 */
@Component
public class MediaDerivation {

    private final MediaRepository repository;
    private final MediaStorage storage;
    private final ImageVariantProcessor variants;
    private final VideoProbe videoProbe;

    public MediaDerivation(MediaRepository repository, MediaStorage storage, ImageVariantProcessor variants,
                           VideoProbe videoProbe) {
        this.repository = repository;
        this.storage = storage;
        this.variants = variants;
        this.videoProbe = videoProbe;
    }

    /** 派生的目标对象键：排队时先占位，处理时按同一组键写入。 */
    public record Target(String kind, String objectKey) {
    }

    public List<Target> targets(MediaAsset asset) {
        String base = asset.projectId() + "/derived/" + asset.id();
        if (asset.contentType().startsWith("video/")) {
            return List.of(new Target("THUMBNAIL", base + "/cover.jpg"));
        }
        if (asset.contentType().startsWith("image/")) {
            return List.of(new Target("THUMBNAIL", base + "/thumb.jpg"),
                    new Target("COMPRESSED", base + "/compressed.jpg"));
        }
        return List.of();
    }

    /** 按素材类型生成派生；单条派生失败只记录在派生行上，不抛出。 */
    public void derive(MediaAsset asset) {
        if (asset.contentType().startsWith("video/")) {
            deriveVideoCover(asset);
            return;
        }
        if (asset.contentType().startsWith("image/")) {
            deriveImage(asset);
            return;
        }
        throw new IllegalStateException("该素材类型没有可生成的派生: " + asset.contentType());
    }

    private void deriveImage(MediaAsset asset) {
        byte[] original = storage.read(asset.objectKey());
        List<Target> targets = targets(asset);
        applyVariant(asset, targets.get(0), variants.thumbnail(original), "无法解析为图片");
        applyVariant(asset, targets.get(1), variants.compressed(original), "无法解析为图片");
    }

    /** 视频封面：抽帧后按缩略图规格输出 JPEG，抽不到帧就记失败原因。 */
    private void deriveVideoCover(MediaAsset asset) {
        Target target = targets(asset).get(0);
        VideoProbe.Result result = videoProbe.probe(storage.read(asset.objectKey()));
        if (result == null) {
            repository.upsertVariant(failed(asset, target, "无法解析视频规格（需 MP4/MOV）"));
            return;
        }
        repository.updateVideoMetadata(asset.id(), result.durationMs(), result.width(), result.height());
        ImageVariantProcessor.Variant cover = variants.fromImage(result.coverFrame(),
                ImageVariantProcessor.THUMBNAIL_MAX_EDGE, 0.8f);
        applyVariant(asset, target, cover, "封面帧抽取失败");
    }

    private void applyVariant(MediaAsset asset, Target target, ImageVariantProcessor.Variant generated,
                              String failureReason) {
        if (generated == null) {
            repository.upsertVariant(failed(asset, target, failureReason));
            return;
        }
        storage.put(target.objectKey(), generated.contentType(), generated.bytes().length,
                new ByteArrayInputStream(generated.bytes()));
        repository.upsertVariant(new MediaRepository.VariantRow(UUID.randomUUID().toString(), asset.id(),
                target.kind(), target.objectKey(), generated.contentType(), generated.width(), generated.height(),
                (long) generated.bytes().length, "READY", null, Instant.now()));
    }

    private MediaRepository.VariantRow failed(MediaAsset asset, Target target, String reason) {
        return new MediaRepository.VariantRow(UUID.randomUUID().toString(), asset.id(), target.kind(),
                target.objectKey(), null, null, null, null, "FAILED", reason, Instant.now());
    }

    /** 失败原因按列宽收敛，避免 1406 打断状态写入。 */
    public static String cropError(String error) {
        if (error == null) {
            return null;
        }
        return error.length() > 500 ? error.substring(0, 500) : error;
    }
}
