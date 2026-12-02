package cn.itence.geo.media;

import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import cn.itence.geo.common.audit.AuditRecorder;
import cn.itence.geo.common.auth.AuthenticatedOperator;
import cn.itence.geo.common.error.BusinessException;
import cn.itence.geo.common.error.ErrorCode;
import cn.itence.geo.project.ClientProject;
import cn.itence.geo.project.ProjectAccessGuard;

/**
 * 媒体入库：短期签名直传 + 服务端校验，另提供经 API 中转的上传入口，
 * 供未配置桶跨域（CORS）的本地环境使用。两种入口共用同一入库校验（R02）。
 */
@Component
public class MediaService {

    private final MediaRepository repository;
    private final MediaStorage storage;
    private final ProjectAccessGuard guard;
    private final AuditRecorder audit;
    private final ImageVariantProcessor variants;
    private final VideoProbe videoProbe;
    private final long maxImageBytes;
    private final long maxVideoBytes;
    private final Duration uploadTtl;
    private final Duration downloadTtl;
    private final long maxVideoDurationMs;

    public MediaService(MediaRepository repository, MediaStorage storage, ProjectAccessGuard guard,
                        AuditRecorder audit, ImageVariantProcessor variants, VideoProbe videoProbe,
                        @Value("${geo.media.max-image-bytes:15728640}") long maxImageBytes,
                        @Value("${geo.media.max-video-bytes:209715200}") long maxVideoBytes,
                        @Value("${geo.storage.upload-ttl-minutes:15}") int uploadTtlMinutes,
                        @Value("${geo.storage.download-ttl-minutes:15}") int downloadTtlMinutes,
                        @Value("${geo.media.max-video-duration-seconds:300}") int maxVideoDurationSeconds) {
        this.repository = repository;
        this.storage = storage;
        this.guard = guard;
        this.audit = audit;
        this.variants = variants;
        this.videoProbe = videoProbe;
        this.maxVideoDurationMs = maxVideoDurationSeconds * 1000L;
        this.maxImageBytes = maxImageBytes;
        this.maxVideoBytes = maxVideoBytes;
        this.uploadTtl = Duration.ofMinutes(uploadTtlMinutes);
        this.downloadTtl = Duration.ofMinutes(downloadTtlMinutes);
    }

    public record UploadTicket(String assetId, String objectKey, String method, String uploadUrl,
                               Map<String, String> headers, Instant expiresAt) {
    }

    public record AssetResponse(String id, String projectId, String groupId, String source,
                                String originalName, String contentType, long sizeBytes, Integer width,
                                Integer height, Long durationMs, String checksum, String status,
                                Instant createdAt, Instant completedAt) {
        static AssetResponse of(MediaAsset asset) {
            return new AssetResponse(asset.id(), asset.projectId(), asset.groupId(), asset.source(),
                    asset.originalName(), asset.contentType(), asset.sizeBytes(), asset.width(), asset.height(),
                    asset.durationMs(), asset.checksum(), asset.status(), asset.createdAt(), asset.completedAt());
        }
    }

    public record GroupResponse(String id, String projectId, String name, Instant createdAt) {
        static GroupResponse of(MediaGroup group) {
            return new GroupResponse(group.id(), group.projectId(), group.name(), group.createdAt());
        }
    }

    @Transactional
    public UploadTicket createUpload(AuthenticatedOperator operator, String projectId, String fileName,
                                     String contentType, long sizeBytes) {
        ClientProject project = guard.requirePlanEditor(operator, projectId);
        String type = MediaValidation.requireContentType(contentType);
        String name = MediaValidation.requireFileName(fileName);
        MediaValidation.requireExtensionMatches(name, type);
        long maxBytes = MediaValidation.maxBytesFor(type, maxImageBytes, maxVideoBytes);
        MediaValidation.requireSize(type, sizeBytes, maxBytes);

        String assetId = UUID.randomUUID().toString();
        String objectKey = MediaValidation.objectKey(project.id(), assetId, name);
        Instant now = Instant.now();
        MediaAsset asset = new MediaAsset(assetId, operator.tenantId(), project.id(), null, "MANUAL", name,
                objectKey, type, sizeBytes, null, null, null, null, "PENDING", operator.memberId(), now, now, null);
        repository.insertAsset(asset);
        MediaStorage.PresignedUpload presigned = storage.presignPut(objectKey, type, uploadTtl);
        audit.record(new AuditRecorder.AuditEntry(operator.tenantId(), operator.memberId(), "media.upload.created",
                "media_asset", assetId, null, Map.of("projectId", project.id(), "fileName", name, "contentType", type)));
        return new UploadTicket(assetId, objectKey, presigned.method(), presigned.url(),
                presigned.headers(), presigned.expiresAt());
    }

    /** 直传完成后校验对象：大小、实际类型与摘要，通过才置为 READY。 */
    @Transactional
    public AssetResponse complete(AuthenticatedOperator operator, String assetId, String clientChecksum) {
        MediaAsset asset = requireAssetForWrite(operator, assetId);
        if ("READY".equals(asset.status())) {
            return AssetResponse.of(asset);
        }
        if (!"PENDING".equals(asset.status())) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "素材当前状态不可完成上传: " + asset.status());
        }
        MediaStorage.StoredObject stored = storage.stat(asset.objectKey());
        long maxBytes = MediaValidation.maxBytesFor(asset.contentType(), maxImageBytes, maxVideoBytes);
        MediaValidation.requireSize(asset.contentType(), stored.size(), maxBytes);
        if (stored.contentType() != null && !stored.contentType().isBlank()
                && !stored.contentType().equalsIgnoreCase(asset.contentType())) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED,
                    "对象实际类型与声明不一致: " + stored.contentType());
        }
        if (clientChecksum != null && !clientChecksum.isBlank() && stored.checksum() != null
                && !clientChecksum.equalsIgnoreCase(stored.checksum())) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "对象摘要与客户端声明不一致");
        }
        if (asset.contentType().startsWith("video/")) {
            validateVideo(asset);
        }
        repository.markReady(asset.id(), stored.size(), asset.contentType(), stored.checksum(), Instant.now());
        audit.record(new AuditRecorder.AuditEntry(operator.tenantId(), operator.memberId(), "media.asset.ready",
                "media_asset", asset.id(), null,
                Map.of("sizeBytes", stored.size(), "contentType", asset.contentType())));
        // 派生失败不影响入库本身：记录失败原因，可稍后重新处理
        deriveQuietly(asset.id());
        return AssetResponse.of(repository.findAsset(asset.id())
                .orElseThrow(() -> new BusinessException(ErrorCode.INTERNAL_ERROR, null)));
    }

    /** 经 API 中转上传（本地环境未配置桶 CORS 时使用）。 */
    @Transactional
    public AssetResponse uploadDirect(AuthenticatedOperator operator, String assetId, MultipartFile file) {
        MediaAsset asset = requireAssetForWrite(operator, assetId);
        if (!"PENDING".equals(asset.status())) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "素材当前状态不可上传: " + asset.status());
        }
        if (file == null || file.isEmpty()) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "上传内容为空");
        }
        long maxBytes = MediaValidation.maxBytesFor(asset.contentType(), maxImageBytes, maxVideoBytes);
        MediaValidation.requireSize(asset.contentType(), file.getSize(), maxBytes);
        if (file.getContentType() != null && !file.getContentType().isBlank()
                && !file.getContentType().equalsIgnoreCase(asset.contentType())) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED,
                    "上传类型与登记类型不一致: " + file.getContentType());
        }
        try (InputStream content = file.getInputStream()) {
            storage.put(asset.objectKey(), asset.contentType(), file.getSize(), content);
        } catch (IOException ex) {
            throw new BusinessException(ErrorCode.MEDIA_STORAGE_UNAVAILABLE, "读取上传内容失败");
        }
        return complete(operator, assetId, null);
    }

    public List<AssetResponse> list(AuthenticatedOperator operator, String projectId, String status,
                                    String groupId, String source) {
        ClientProject project = guard.requireViewable(operator, projectId);
        String normalizedStatus = status == null || status.isBlank() ? null : status.trim().toUpperCase();
        if (normalizedStatus != null && !List.of("PENDING", "READY", "ARCHIVED").contains(normalizedStatus)) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "状态取值不受支持: " + status);
        }
        String normalizedSource = source == null || source.isBlank() ? null : source.trim().toUpperCase();
        return repository.listAssets(operator.tenantId(), project.id(), normalizedStatus, groupId, normalizedSource)
                .stream().map(AssetResponse::of).collect(Collectors.toList());
    }

    @Transactional
    public AssetResponse update(AuthenticatedOperator operator, String assetId, String groupId, boolean archive) {
        MediaAsset asset = requireAssetForWrite(operator, assetId);
        if (groupId != null && !groupId.isBlank()) {
            MediaGroup group = repository.findGroup(groupId)
                    .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null));
            if (!group.projectId().equals(asset.projectId())) {
                throw new BusinessException(ErrorCode.VALIDATION_FAILED, "分组不属于该素材所在项目");
            }
        }
        String status = archive ? "ARCHIVED" : ("READY".equals(asset.status()) ? "READY" : asset.status());
        repository.updateGroupAndStatus(asset.id(), groupId, status, groupId == null);
        audit.record(new AuditRecorder.AuditEntry(operator.tenantId(), operator.memberId(),
                archive ? "media.asset.archived" : "media.asset.updated", "media_asset", asset.id(), null,
                groupId == null ? Map.of("status", status) : Map.of("status", status, "groupId", groupId)));
        return AssetResponse.of(repository.findAsset(asset.id())
                .orElseThrow(() -> new BusinessException(ErrorCode.INTERNAL_ERROR, null)));
    }

    public record VariantResponse(String kind, String contentType, Integer width, Integer height, Long sizeBytes,
                                  String status, String error, Instant createdAt) {
        static VariantResponse of(MediaRepository.VariantRow row) {
            return new VariantResponse(row.kind(), row.contentType(), row.width(), row.height(), row.sizeBytes(),
                    row.status(), row.error(), row.createdAt());
        }
    }

    public record DownloadLink(String kind, String url, Instant expiresAt) {
    }

    public record Thumbnail(byte[] bytes, String contentType) {
    }

    /** 重新生成派生（补历史素材或处理失败后重试）。 */
    @Transactional
    public List<VariantResponse> regenerateVariants(AuthenticatedOperator operator, String assetId) {
        MediaAsset asset = requireAssetForWrite(operator, assetId);
        if (!"READY".equals(asset.status())) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "素材尚未入库完成，无法派生");
        }
        if (asset.contentType().startsWith("video/")) {
            deriveVideoCover(asset);
        } else if (asset.contentType().startsWith("image/")) {
            derive(asset);
        } else {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "该素材类型没有可生成的派生");
        }
        audit.record(new AuditRecorder.AuditEntry(operator.tenantId(), operator.memberId(),
                "media.variant.regenerated", "media_asset", asset.id(), null, Map.of()));
        return listVariants(operator, assetId);
    }

    public List<VariantResponse> listVariants(AuthenticatedOperator operator, String assetId) {
        MediaAsset asset = requireAssetVisible(operator, assetId);
        return repository.listVariants(asset.id()).stream().map(VariantResponse::of).toList();
    }

    /** 原件或派生的短期下载地址。 */
    public DownloadLink downloadUrl(AuthenticatedOperator operator, String assetId, String kind) {
        MediaAsset asset = requireAssetVisible(operator, assetId);
        String normalized = kind == null || kind.isBlank() ? "ORIGINAL" : kind.trim().toUpperCase();
        String objectKey;
        if ("ORIGINAL".equals(normalized)) {
            objectKey = asset.objectKey();
        } else {
            MediaRepository.VariantRow variant = repository.findVariant(asset.id(), normalized)
                    .filter(row -> "READY".equals(row.status()))
                    .orElseThrow(() -> new BusinessException(ErrorCode.VALIDATION_FAILED,
                            "该素材没有可用的 " + normalized + " 版本", "先重新生成派生再下载"));
            objectKey = variant.objectKey();
        }
        MediaStorage.PresignedUpload presigned = storage.presignGet(objectKey, downloadTtl);
        return new DownloadLink(normalized, presigned.url(), presigned.expiresAt());
    }

    /** 缩略图字节：没有派生时按需生成，供列表预览使用。 */
    public Thumbnail thumbnail(AuthenticatedOperator operator, String assetId) {
        MediaAsset asset = requireAssetVisible(operator, assetId);
        MediaRepository.VariantRow variant = repository.findVariant(asset.id(), "THUMBNAIL")
                .filter(row -> "READY".equals(row.status()))
                .orElse(null);
        if (variant != null) {
            return new Thumbnail(storage.read(variant.objectKey()), variant.contentType());
        }
        byte[] original = storage.read(asset.objectKey());
        ImageVariantProcessor.Variant generated = variants.thumbnail(original);
        if (generated == null) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "该素材不是可预览的图片");
        }
        return new Thumbnail(generated.bytes(), generated.contentType());
    }

    /** 视频规格校验：能解析就必须在时长与分辨率上限内；解析不了留给封面派生记录失败。 */
    private void validateVideo(MediaAsset asset) {
        VideoProbe.Result result = videoProbe.probe(storage.read(asset.objectKey()));
        if (result == null) {
            return;
        }
        if (result.durationMs() > maxVideoDurationMs) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED,
                    "视频时长 " + Math.round(result.durationMs() / 1000.0) + " 秒超过上限 "
                            + (maxVideoDurationMs / 1000) + " 秒");
        }
        if (result.width() > 4096 || result.height() > 4096) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED,
                    "视频分辨率 " + result.width() + "×" + result.height() + " 超过 4096 上限");
        }
    }

    private void deriveQuietly(String assetId) {
        try {
            repository.findAsset(assetId).ifPresent(asset -> {
                if (asset.contentType().startsWith("image/")) {
                    derive(asset);
                } else if (asset.contentType().startsWith("video/")) {
                    deriveVideoCover(asset);
                }
            });
        } catch (RuntimeException ex) {
            // 记录失败状态，不打断入库响应
            MediaRepository.VariantRow failed = new MediaRepository.VariantRow(UUID.randomUUID().toString(),
                    assetId, "THUMBNAIL", assetObjectKey(assetId), null, null, null, null, "FAILED",
                    crop(ex.getMessage()), Instant.now());
            repository.upsertVariant(failed);
        }
    }

    /** 视频封面：抽帧后按缩略图规格输出 JPEG，抽不到帧就记失败原因。 */
    private void deriveVideoCover(MediaAsset asset) {
        String objectKey = asset.projectId() + "/derived/" + asset.id() + "/cover.jpg";
        VideoProbe.Result result = videoProbe.probe(storage.read(asset.objectKey()));
        if (result == null) {
            repository.upsertVariant(new MediaRepository.VariantRow(UUID.randomUUID().toString(), asset.id(),
                    "THUMBNAIL", objectKey, null, null, null, null, "FAILED",
                    "无法解析视频规格（需 MP4/MOV）", Instant.now()));
            return;
        }
        repository.updateVideoMetadata(asset.id(), result.durationMs(), result.width(), result.height());
        ImageVariantProcessor.Variant cover = variants.fromImage(result.coverFrame(),
                ImageVariantProcessor.THUMBNAIL_MAX_EDGE, 0.8f);
        if (cover == null) {
            repository.upsertVariant(new MediaRepository.VariantRow(UUID.randomUUID().toString(), asset.id(),
                    "THUMBNAIL", objectKey, null, null, null, null, "FAILED",
                    "封面帧抽取失败", Instant.now()));
            return;
        }
        storage.put(objectKey, cover.contentType(), cover.bytes().length,
                new java.io.ByteArrayInputStream(cover.bytes()));
        repository.upsertVariant(new MediaRepository.VariantRow(UUID.randomUUID().toString(), asset.id(),
                "THUMBNAIL", objectKey, cover.contentType(), cover.width(), cover.height(),
                (long) cover.bytes().length, "READY", null, Instant.now()));
    }

    private void derive(MediaAsset asset) {
        byte[] original = storage.read(asset.objectKey());
        applyVariant(asset, "THUMBNAIL", asset.projectId() + "/derived/" + asset.id() + "/thumb.jpg",
                variants.thumbnail(original));
        applyVariant(asset, "COMPRESSED", asset.projectId() + "/derived/" + asset.id() + "/compressed.jpg",
                variants.compressed(original));
    }

    private void applyVariant(MediaAsset asset, String kind, String objectKey,
                              ImageVariantProcessor.Variant generated) {
        if (generated == null) {
            repository.upsertVariant(new MediaRepository.VariantRow(UUID.randomUUID().toString(), asset.id(), kind,
                    objectKey, null, null, null, null, "FAILED", "无法解析为图片", Instant.now()));
            return;
        }
        storage.put(objectKey, generated.contentType(), generated.bytes().length,
                new java.io.ByteArrayInputStream(generated.bytes()));
        repository.upsertVariant(new MediaRepository.VariantRow(UUID.randomUUID().toString(), asset.id(), kind,
                objectKey, generated.contentType(), generated.width(), generated.height(),
                (long) generated.bytes().length, "READY", null, Instant.now()));
    }

    private String assetObjectKey(String assetId) {
        return repository.findAsset(assetId).map(MediaAsset::objectKey).orElse("");
    }

    private String crop(String error) {
        if (error == null) {
            return null;
        }
        return error.length() > 500 ? error.substring(0, 500) : error;
    }

    private MediaAsset requireAssetVisible(AuthenticatedOperator operator, String assetId) {
        MediaAsset asset = repository.findAsset(assetId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null));
        if (!asset.tenantId().equals(operator.tenantId())) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null);
        }
        guard.requireViewable(operator, asset.projectId());
        return asset;
    }

    public List<GroupResponse> listGroups(AuthenticatedOperator operator, String projectId) {
        ClientProject project = guard.requireViewable(operator, projectId);
        return repository.listGroups(operator.tenantId(), project.id()).stream()
                .map(GroupResponse::of).collect(Collectors.toList());
    }

    @Transactional
    public GroupResponse createGroup(AuthenticatedOperator operator, String projectId, String name) {
        ClientProject project = guard.requirePlanEditor(operator, projectId);
        String trimmed = name == null ? "" : name.trim();
        if (trimmed.isEmpty() || trimmed.length() > 64) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "分组名称需为 1～64 个字符");
        }
        MediaGroup group = new MediaGroup(UUID.randomUUID().toString(), operator.tenantId(), project.id(),
                trimmed, Instant.now());
        try {
            repository.insertGroup(group);
        } catch (DuplicateKeyException duplicate) {
            throw new BusinessException(ErrorCode.CONFLICT, "同项目下已存在同名素材分组");
        }
        audit.record(new AuditRecorder.AuditEntry(operator.tenantId(), operator.memberId(), "media.group.created",
                "media_group", group.id(), null, Map.of("name", trimmed)));
        return GroupResponse.of(group);
    }

    private MediaAsset requireAssetForWrite(AuthenticatedOperator operator, String assetId) {
        MediaAsset asset = repository.findAsset(assetId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null));
        if (!asset.tenantId().equals(operator.tenantId())) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null);
        }
        guard.requirePlanEditor(operator, asset.projectId());
        return asset;
    }
}