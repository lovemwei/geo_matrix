package cn.itence.geo.media;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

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

    /** 列表单页上限与批量重算上限：与前端分页、批量选择保持一致。 */
    private static final int MAX_PAGE_SIZE = 200;
    private static final int MAX_BATCH_SIZE = 100;
    /** 批量下载：单次最多 50 个素材、总量不超过 300MB，避免一次打包把内存与带宽打满。 */
    private static final int MAX_BATCH_DOWNLOAD = 50;
    private static final long MAX_BATCH_DOWNLOAD_BYTES = 300L * 1024 * 1024;
    private static final DateTimeFormatter ZIP_STAMP = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");

    private final MediaRepository repository;
    private final MediaStorage storage;
    private final ProjectAccessGuard guard;
    private final AuditRecorder audit;
    private final ImageVariantProcessor variants;
    private final VideoProbe videoProbe;
    private final MediaProcessingRepository jobs;
    private final MediaDerivation derivation;
    private final long maxImageBytes;
    private final long maxVideoBytes;
    private final Duration uploadTtl;
    private final Duration downloadTtl;
    private final long maxVideoDurationMs;

    public MediaService(MediaRepository repository, MediaStorage storage, ProjectAccessGuard guard,
                        AuditRecorder audit, ImageVariantProcessor variants, VideoProbe videoProbe,
                        MediaProcessingRepository jobs, MediaDerivation derivation,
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
        this.jobs = jobs;
        this.derivation = derivation;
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
        public static AssetResponse of(MediaAsset asset) {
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
        // 派生交给 Worker：入库响应只排队，缩略图与压缩版稍后就绪（设计文档 §5、§7）
        queueDerivation(asset, operator.memberId(), "DERIVE");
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

    /**
     * 素材列表：按 (创建时间, id) 倒序游标分页。beforeId 传上一页最后一条的 id，
     * 不传即第一页；limit 夹在 1～200，默认 200。
     */
    public List<AssetResponse> list(AuthenticatedOperator operator, String projectId, String status,
                                    String groupId, String source, String name, String beforeId, int limit) {
        ClientProject project = guard.requireViewable(operator, projectId);
        if (limit < 1 || limit > MAX_PAGE_SIZE) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED,
                    "每页素材数须在 1 至 " + MAX_PAGE_SIZE + " 之间");
        }
        String normalizedStatus = status == null || status.isBlank() ? null : status.trim().toUpperCase();
        if (normalizedStatus != null && !List.of("PENDING", "READY", "ARCHIVED").contains(normalizedStatus)) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "状态取值不受支持: " + status);
        }
        String normalizedSource = source == null || source.isBlank() ? null : source.trim().toUpperCase();
        String normalizedName = name == null || name.isBlank() ? null : name.trim();
        if (normalizedName != null && normalizedName.length() > 64) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "文件名关键字最长 64 个字符");
        }
        MediaAsset before = null;
        if (beforeId != null && !beforeId.isBlank()) {
            before = repository.findAsset(beforeId.trim())
                    .filter(asset -> operator.tenantId().equals(asset.tenantId())
                            && project.id().equals(asset.projectId()))
                    .orElseThrow(() -> new BusinessException(ErrorCode.VALIDATION_FAILED, "分页游标无效"));
        }
        return repository.listAssets(operator.tenantId(), project.id(), normalizedStatus, groupId,
                        normalizedSource, normalizedName, before, limit)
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

    /** 重新生成派生：只排队，由 Worker 执行；已有可用派生在重算完成前继续可读。 */
    @Transactional
    public List<VariantResponse> regenerateVariants(AuthenticatedOperator operator, String assetId) {
        MediaAsset asset = requireAssetForWrite(operator, assetId);
        if (!"READY".equals(asset.status())) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "素材尚未入库完成，无法派生");
        }
        if (!asset.contentType().startsWith("video/") && !asset.contentType().startsWith("image/")) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "该素材类型没有可生成的派生");
        }
        queueDerivation(asset, operator.memberId(), "REGENERATE");
        return listVariants(operator, assetId);
    }

    public record BatchRegenerateResult(int requested, int queued, int skipped, List<BatchFailure> failures) {
    }

    public record BatchFailure(String assetId, String message) {
    }

    /**
     * 批量重算派生：单次最多 100 个，逐条隔离失败。未入库、非图片视频的素材计入跳过；
     * 不属于本项目或无权的 id 计入失败。只排队，实际处理由 Worker 完成。
     */
    public BatchRegenerateResult regenerateBatch(AuthenticatedOperator operator, String projectId,
                                                 List<String> assetIds) {
        ClientProject project = guard.requirePlanEditor(operator, projectId);
        List<String> ids = assetIds == null ? List.of() : assetIds.stream()
                .filter(java.util.Objects::nonNull)
                .map(String::trim)
                .filter(id -> !id.isEmpty())
                .distinct()
                .toList();
        if (ids.isEmpty()) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "请选择要重算派生的素材");
        }
        if (ids.size() > MAX_BATCH_SIZE) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED,
                    "单次最多重算 " + MAX_BATCH_SIZE + " 个素材");
        }
        int queued = 0;
        int skipped = 0;
        List<BatchFailure> failures = new java.util.ArrayList<>();
        for (String id : ids) {
            MediaAsset asset = repository.findAsset(id).orElse(null);
            if (asset == null || !operator.tenantId().equals(asset.tenantId())
                    || !project.id().equals(asset.projectId())) {
                failures.add(new BatchFailure(id, "素材不存在或不属于该项目"));
                continue;
            }
            if (!"READY".equals(asset.status())
                    || (!asset.contentType().startsWith("image/") && !asset.contentType().startsWith("video/"))) {
                skipped++;
                continue;
            }
            try {
                queueDerivation(asset, operator.memberId(), "REGENERATE");
                queued++;
            } catch (RuntimeException ex) {
                failures.add(new BatchFailure(id, MediaDerivation.cropError(ex.getMessage())));
            }
        }
        audit.record(new AuditRecorder.AuditEntry(operator.tenantId(), operator.memberId(),
                "media.variant.batch_queued", "client_project", project.id(), null,
                Map.of("requested", ids.size(), "queued", queued, "skipped", skipped,
                        "failed", failures.size())));
        return new BatchRegenerateResult(ids.size(), queued, skipped, failures);
    }

    /** 排队派生：写一条未完成任务并给派生行占位，重复提交复用已有任务。 */
    public void queueDerivation(MediaAsset asset, String operatorId, String kind) {
        Instant now = Instant.now();
        String jobId = jobs.enqueue(asset.tenantId(), asset.projectId(), asset.id(), kind, operatorId, now)
                .orElse(null);
        for (MediaDerivation.Target target : derivation.targets(asset)) {
            repository.ensureVariantPending(asset, target.kind(), target.objectKey(), now);
        }
        Map<String, Object> detail = new java.util.LinkedHashMap<>();
        detail.put("kind", kind);
        if (jobId != null) {
            detail.put("jobId", jobId);
        }
        audit.record(new AuditRecorder.AuditEntry(asset.tenantId(), operatorId, "media.variants.queued",
                "media_asset", asset.id(), null, detail));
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

    /** 批量下载的内容清单：先校验再写流，避免打包到一半才发现某个素材不可访问。 */
    public record BatchPackage(String filename, List<MediaAsset> assets, long totalBytes) {
    }

    /** 组装批量下载包：去重、校验归属与状态，并限制总量。 */
    public BatchPackage prepareBatchDownload(AuthenticatedOperator operator, String projectId,
                                             List<String> assetIds) {
        if (assetIds == null || assetIds.isEmpty()) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "请至少选择 1 个素材");
        }
        if (assetIds.size() > MAX_BATCH_DOWNLOAD) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED,
                    "单次最多打包 " + MAX_BATCH_DOWNLOAD + " 个素材");
        }
        ClientProject project = guard.requireViewable(operator, projectId);
        List<MediaAsset> assets = new ArrayList<>();
        long totalBytes = 0;
        for (String assetId : assetIds) {
            if (assetId == null || assetId.isBlank()) {
                continue;
            }
            if (assets.stream().anyMatch(row -> row.id().equals(assetId.trim()))) {
                continue;
            }
            MediaAsset asset = repository.findAsset(assetId.trim())
                    .filter(row -> operator.tenantId().equals(row.tenantId()) && project.id().equals(row.projectId()))
                    .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, "素材不存在或不可访问"));
            if (!List.of("READY", "ARCHIVED").contains(asset.status())) {
                throw new BusinessException(ErrorCode.CONFLICT, "素材尚未上传完成，暂时不能下载");
            }
            totalBytes += asset.sizeBytes();
            assets.add(asset);
        }
        if (assets.isEmpty()) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "请至少选择 1 个素材");
        }
        if (totalBytes > MAX_BATCH_DOWNLOAD_BYTES) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED,
                    "单次打包总量需不超过 " + (MAX_BATCH_DOWNLOAD_BYTES / 1024 / 1024) + "MB，请分次下载");
        }
        return new BatchPackage("media-batch-" + LocalDateTime.now().format(ZIP_STAMP) + ".zip", assets, totalBytes);
    }

    /** 先把 ZIP 完整写到临时文件再返回路径：存储读取失败时在响应提交前抛错，不会回出半截损坏包。 */
    public Path buildBatchFile(BatchPackage bundle) throws IOException {
        Path temp = Files.createTempFile("geo-media-batch-", ".zip");
        try {
            try (OutputStream output = Files.newOutputStream(temp)) {
                writeBatch(bundle, output);
            }
            return temp;
        } catch (IOException | RuntimeException ex) {
            try {
                Files.deleteIfExists(temp);
            } catch (IOException cleanup) {
                // 清理失败不掩盖原始错误
                ex.addSuppressed(cleanup);
            }
            throw ex;
        }
    }

    /** 把清单写成 ZIP：按选择顺序编号，原名保留为可读后缀。 */
    public void writeBatch(BatchPackage bundle, OutputStream output) throws IOException {
        try (ZipOutputStream zip = new ZipOutputStream(output, StandardCharsets.UTF_8)) {
            int index = 0;
            for (MediaAsset asset : bundle.assets()) {
                String name = String.format(Locale.ROOT, "media/%02d-%s.%s", ++index,
                        safeStem(asset.originalName()), extensionOf(asset));
                try (InputStream file = storage.openStream(asset.objectKey())) {
                    zip.putNextEntry(new ZipEntry(name));
                    long copied;
                    try {
                        copied = file.transferTo(zip);
                    } catch (IOException ex) {
                        throw new BusinessException(ErrorCode.MEDIA_STORAGE_UNAVAILABLE,
                                "读取素材内容失败，请稍后重试", ex.getClass().getSimpleName());
                    }
                    if (copied != asset.sizeBytes()) {
                        throw new BusinessException(ErrorCode.MEDIA_STORAGE_UNAVAILABLE,
                                "素材大小与入库记录不一致，请刷新后重试");
                    }
                    zip.closeEntry();
                }
            }
        }
    }

    private static String safeStem(String originalName) {
        String name = originalName == null || originalName.isBlank() ? "asset" : originalName.trim();
        int dot = name.lastIndexOf('.');
        if (dot > 0) {
            name = name.substring(0, dot);
        }
        name = name.replaceAll("[\\\\/:*?\"<>|\\s]+", "_");
        return name.length() > 60 ? name.substring(0, 60) : name;
    }

    /** 扩展名以入库时的实际类型为准，未知类型退回文件名后缀。 */
    private static String extensionOf(MediaAsset asset) {
        String byType = switch (asset.contentType()) {
            case "image/jpeg" -> "jpg";
            case "image/png" -> "png";
            case "image/webp" -> "webp";
            case "video/mp4" -> "mp4";
            case "video/quicktime" -> "mov";
            default -> null;
        };
        if (byType != null) {
            return byType;
        }
        String name = asset.originalName() == null ? "" : asset.originalName();
        int dot = name.lastIndexOf('.');
        return dot > 0 && dot < name.length() - 1 ? name.substring(dot + 1).toLowerCase(Locale.ROOT) : "bin";
    }

    /** 缩略图字节：没有派生时按需生成，供列表预览使用。 */
    public Thumbnail thumbnail(AuthenticatedOperator operator, String assetId) {
        MediaAsset asset = requireAssetVisible(operator, assetId);
        MediaRepository.VariantRow thumbnail = repository.findVariant(asset.id(), "THUMBNAIL").orElse(null);
        if (thumbnail != null && "READY".equals(thumbnail.status())) {
            return new Thumbnail(storage.read(thumbnail.objectKey()), thumbnail.contentType());
        }
        if (asset.contentType().startsWith("video/")) {
            // 视频封面由 Worker 抽帧：区分"生成中"与"解析失败"，不拿原件当图片解析
            String reason = thumbnail != null && "FAILED".equals(thumbnail.status()) && thumbnail.error() != null
                    ? "封面帧生成失败：" + thumbnail.error()
                    : "封面帧生成中，请稍后重试";
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, reason);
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