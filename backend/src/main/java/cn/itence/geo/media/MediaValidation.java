package cn.itence.geo.media;

import java.util.Locale;
import java.util.Set;

import cn.itence.geo.common.error.BusinessException;
import cn.itence.geo.common.error.ErrorCode;

/**
 * 素材入库前的结构校验：格式白名单、大小上限、扩展名与声明类型一致、对象键安全。
 * 渠道规格与压缩参数在后续媒体处理阶段判定（R02、R08）。
 */
public final class MediaValidation {

    /** 图片与视频的可用类型白名单；SVG 可携带脚本，先不接收。 */
    static final Set<String> IMAGE_TYPES = Set.of("image/jpeg", "image/png", "image/webp");
    static final Set<String> VIDEO_TYPES = Set.of("video/mp4", "video/quicktime");

    static final long DEFAULT_MAX_IMAGE_BYTES = 15L * 1024 * 1024;
    static final long DEFAULT_MAX_VIDEO_BYTES = 200L * 1024 * 1024;

    private MediaValidation() {
    }

    public static String requireContentType(String contentType) {
        if (contentType == null || contentType.isBlank()) {
            throw invalid("素材类型不能为空");
        }
        String normalized = contentType.trim().toLowerCase(Locale.ROOT);
        if (!IMAGE_TYPES.contains(normalized) && !VIDEO_TYPES.contains(normalized)) {
            throw invalid("暂不支持该素材类型: " + contentType + "，可用 image/jpeg、image/png、image/webp、video/mp4、video/quicktime");
        }
        return normalized;
    }

    public static boolean isImage(String contentType) {
        return IMAGE_TYPES.contains(contentType);
    }

    public static long maxBytesFor(String contentType, long configuredImageMax, long configuredVideoMax) {
        long fallback = isImage(contentType) ? DEFAULT_MAX_IMAGE_BYTES : DEFAULT_MAX_VIDEO_BYTES;
        long configured = isImage(contentType) ? configuredImageMax : configuredVideoMax;
        return configured > 0 ? configured : fallback;
    }

    public static long requireSize(String contentType, long sizeBytes, long maxBytes) {
        if (sizeBytes <= 0) {
            throw invalid("素材大小需大于 0");
        }
        if (sizeBytes > maxBytes) {
            throw invalid("素材超过上限 " + (maxBytes / 1024 / 1024) + "MB");
        }
        return sizeBytes;
    }

    public static String requireFileName(String fileName) {
        if (fileName == null || fileName.isBlank()) {
            throw invalid("文件名不能为空");
        }
        String trimmed = fileName.trim();
        if (trimmed.length() > 255) {
            throw invalid("文件名最长 255 个字符");
        }
        if (trimmed.contains("/") || trimmed.contains("\\") || trimmed.contains("..")) {
            throw invalid("文件名不能包含路径分隔符");
        }
        return trimmed;
    }

    /** 扩展名需与声明类型一致，避免把 .exe 声明成图片后直接对外提供。 */
    public static void requireExtensionMatches(String fileName, String contentType) {
        String lower = fileName.toLowerCase(Locale.ROOT);
        boolean ok = switch (contentType) {
            case "image/jpeg" -> lower.endsWith(".jpg") || lower.endsWith(".jpeg");
            case "image/png" -> lower.endsWith(".png");
            case "image/webp" -> lower.endsWith(".webp");
            case "video/mp4" -> lower.endsWith(".mp4");
            case "video/quicktime" -> lower.endsWith(".mov");
            default -> false;
        };
        if (!ok) {
            throw invalid("文件扩展名与素材类型不一致: " + fileName + " / " + contentType);
        }
    }

    /** 对象键：按项目与素材 ID 分区，只保留安全字符。 */
    public static String objectKey(String projectId, String assetId, String fileName) {
        String safe = fileName.replaceAll("[^A-Za-z0-9._-]", "_");
        return "projects/" + projectId + "/media/" + assetId + "/" + safe;
    }

    private static BusinessException invalid(String message) {
        return new BusinessException(ErrorCode.VALIDATION_FAILED, message);
    }
}
