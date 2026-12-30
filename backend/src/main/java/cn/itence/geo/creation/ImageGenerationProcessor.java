package cn.itence.geo.creation;

import java.io.ByteArrayInputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import cn.itence.geo.media.MediaAsset;
import cn.itence.geo.media.MediaRepository;
import cn.itence.geo.media.MediaStorage;
import cn.itence.geo.media.MediaValidation;

/**
 * 图片生成执行：按缺失序号出图并上传对象存储，入库与账务交给 {@link ImageGenerationPersistence}。
 * 序号唯一保证补跑只补缺失张数，既不重复入库也不重复扣费。
 */
@Component
public class ImageGenerationProcessor {

    private static final Logger log = LoggerFactory.getLogger(ImageGenerationProcessor.class);

    private final ImageGenerationRepository generations;
    private final MediaRepository media;
    private final MediaStorage storage;
    private final ImageModel imageModel;
    private final ImageGenerationPersistence persistence;

    public ImageGenerationProcessor(ImageGenerationRepository generations, MediaRepository media,
                                    MediaStorage storage, ImageModel imageModel,
                                    ImageGenerationPersistence persistence) {
        this.generations = generations;
        this.media = media;
        this.storage = storage;
        this.imageModel = imageModel;
        this.persistence = persistence;
    }

    public Optional<ImageGenerationJob> claim() {
        return generations.claimNextJob();
    }

    public void process(ImageGenerationJob job) {
        ImageGeneration generation = null;
        int preCount = 0;
        try {
            generation = generations.findGeneration(job.generationId())
                    .orElseThrow(() -> new IllegalStateException("图片生成请求不存在: " + job.generationId()));
            List<Integer> existing = media.generatedOutputNumbers(job.id());
            List<Integer> missing = missingNumbers(job.requestedCount(), existing);
            preCount = missing.size();
            if (missing.isEmpty()) {
                persistence.finish(job, generation, 0, List.of(), existing.size(), job.attempts());
                return;
            }
            List<byte[]> references = readReferences(generation);
            List<ImageGenerationPersistence.SavedOutput> saved = new ArrayList<>();
            for (Integer number : missing) {
                ImageModel.Rendered rendered = imageModel.render(generation.spec(), number, generation.prompt(),
                        generation.negativePrompt(), references);
                String assetId = UUID.randomUUID().toString();
                String fileName = "ai-image-" + generation.id().substring(0, 8) + "-" + number + ".png";
                String objectKey = MediaValidation.objectKey(generation.projectId(), assetId, fileName);
                storage.put(objectKey, rendered.contentType(), rendered.bytes().length,
                        new ByteArrayInputStream(rendered.bytes()));
                saved.add(new ImageGenerationPersistence.SavedOutput(number, assetId, fileName, objectKey,
                        rendered.contentType(), rendered.bytes().length, rendered.width(), rendered.height(),
                        sha256(rendered.bytes())));
            }
            persistence.finish(job, generation, preCount, saved, existing.size(), job.attempts());
        } catch (RuntimeException ex) {
            log.warn("图片生成任务失败 job={} type={}: {}", job.id(), "IMAGE", ex.getMessage());
            if (generation != null) {
                persistence.fail(job, generation, preCount, ex.getMessage());
            } else {
                generations.completeJob(job.id(), job.succeededCount(), "FAILED", ex.getMessage());
            }
        }
    }

    private List<Integer> missingNumbers(int requested, List<Integer> existing) {
        List<Integer> missing = new ArrayList<>();
        for (int number = 1; number <= requested; number++) {
            if (!existing.contains(number)) {
                missing.add(number);
            }
        }
        return missing;
    }

    /** 参考图按素材对象键读取；图片生成在服务端本地处理，不依赖桶的跨域配置。 */
    private List<byte[]> readReferences(ImageGeneration generation) {
        List<byte[]> references = new ArrayList<>();
        for (String assetId : generation.referenceAssetIds()) {
            MediaAsset asset = media.findAsset(assetId).orElse(null);
            if (asset == null) {
                throw new IllegalStateException("参考图不存在: " + assetId);
            }
            references.add(storage.read(asset.objectKey()));
        }
        return references;
    }

    private String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (Exception ex) {
            throw new IllegalStateException("摘要计算失败", ex);
        }
    }
}
