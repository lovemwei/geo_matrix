package cn.itence.geo.content;

import java.util.LinkedHashSet;
import java.util.List;

import cn.itence.geo.common.error.BusinessException;
import cn.itence.geo.common.error.ErrorCode;

/** 稿件字段规则：标题、话题、描述、图片序列与推广区域。 */
final class ContentValidation {

    static final int TITLE_MAX = 120;
    static final int TOPIC_MAX_COUNT = 20;
    static final int TOPIC_MAX_LENGTH = 40;
    static final int DESCRIPTION_MAX = 4000;
    static final int MEDIA_MAX = 18;
    static final int AREA_MAX = 64;

    private ContentValidation() {
    }

    static String title(String value) {
        if (value == null || value.isBlank()) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "标题不能为空");
        }
        String trimmed = value.trim();
        if (trimmed.length() > TITLE_MAX) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "标题最长 " + TITLE_MAX + " 个字符");
        }
        return trimmed;
    }

    static List<String> topics(List<String> values) {
        if (values == null || values.isEmpty()) {
            return List.of();
        }
        LinkedHashSet<String> unique = new LinkedHashSet<>();
        for (String value : values) {
            if (value == null || value.isBlank()) {
                continue;
            }
            String trimmed = value.trim().replaceFirst("^#", "");
            if (trimmed.isEmpty()) {
                continue;
            }
            if (trimmed.length() > TOPIC_MAX_LENGTH) {
                throw new BusinessException(ErrorCode.VALIDATION_FAILED,
                        "单个话题最长 " + TOPIC_MAX_LENGTH + " 个字符");
            }
            unique.add(trimmed);
        }
        if (unique.size() > TOPIC_MAX_COUNT) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "话题最多 " + TOPIC_MAX_COUNT + " 个");
        }
        return List.copyOf(unique);
    }

    static String description(String value) {
        if (value == null || value.isBlank()) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "描述不能为空");
        }
        String trimmed = value.trim();
        if (trimmed.length() > DESCRIPTION_MAX) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "描述最长 " + DESCRIPTION_MAX + " 个字符");
        }
        return trimmed;
    }

    static List<String> mediaIds(List<String> values) {
        if (values == null || values.isEmpty()) {
            return List.of();
        }
        List<String> unique = values.stream().filter(java.util.Objects::nonNull)
                .map(String::trim).filter(value -> !value.isEmpty()).distinct().toList();
        if (unique.size() > MEDIA_MAX) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "图片最多 " + MEDIA_MAX + " 张");
        }
        return unique;
    }

    static String promotionArea(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String trimmed = value.trim();
        if (trimmed.length() > AREA_MAX) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "推广区域最长 " + AREA_MAX + " 个字符");
        }
        return trimmed;
    }

    static String reviewReason(String decision, String reason) {
        String trimmed = reason == null ? "" : reason.trim();
        if (trimmed.length() > 255) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "理由最长 255 个字符");
        }
        if ("REJECTED".equals(decision) && trimmed.isEmpty()) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "退回需要填写理由");
        }
        return trimmed.isEmpty() ? null : trimmed;
    }
}
