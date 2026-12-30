package cn.itence.geo.mix;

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
 * 快速成片执行：下载冻结的素材 → 交给合成端口 → 上传产物并入库。
 * 产物以（任务号，序号 1）唯一，重试不会重复入库。
 */
@Component
public class VideoMixTaskProcessor {

    private static final Logger log = LoggerFactory.getLogger(VideoMixTaskProcessor.class);

    private final VideoMixTaskRepository tasks;
    private final MediaRepository media;
    private final MediaStorage storage;
    private final VideoComposer composer;
    private final VideoMixPersistence persistence;

    public VideoMixTaskProcessor(VideoMixTaskRepository tasks, MediaRepository media, MediaStorage storage,
                                 VideoComposer composer, VideoMixPersistence persistence) {
        this.tasks = tasks;
        this.media = media;
        this.storage = storage;
        this.composer = composer;
        this.persistence = persistence;
    }

    public Optional<VideoMixTask> claim() {
        return tasks.claimNext();
    }

    public void process(VideoMixTask task) {
        try {
            List<MediaRepository.GeneratedOutput> existing = media.listGeneratedByJob(task.id());
            if (!existing.isEmpty()) {
                // 上一轮已入库但状态没推进：只补状态与账务
                persistence.finishExisting(task, existing.get(0).id(), task.attempts());
                return;
            }
            List<VideoComposer.Clip> clips = new ArrayList<>();
            for (String assetId : task.clipAssetIdList()) {
                MediaAsset asset = media.findAsset(assetId).orElse(null);
                if (asset == null) {
                    throw new IllegalStateException("素材已被删除：" + assetId);
                }
                clips.add(new VideoComposer.Clip(assetId, storage.read(asset.objectKey()), asset.contentType()));
            }
            VideoComposer.Composed composed = composer.compose(new VideoComposer.ComposeRequest(clips,
                    task.title(), task.script(), task.spec(), task.durationSeconds(), task.subtitleEnabled()));
            String assetId = UUID.randomUUID().toString();
            String fileName = "mix-" + task.id().substring(0, 8) + ".mp4";
            String objectKey = MediaValidation.objectKey(task.projectId(), assetId, fileName);
            storage.put(objectKey, composed.contentType(), composed.bytes().length,
                    new ByteArrayInputStream(composed.bytes()));
            persistence.finish(task, composed, assetId, objectKey, fileName, md5(composed.bytes()),
                    task.attempts());
        } catch (RuntimeException ex) {
            log.warn("快速成片任务失败 task={}: {}", task.id(), ex.getMessage());
            persistence.fail(task, task.attempts(), ex.getMessage());
        }
    }

    private String md5(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(bytes));
        } catch (Exception ex) {
            return null;
        }
    }
}
