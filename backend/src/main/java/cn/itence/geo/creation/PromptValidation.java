package cn.itence.geo.creation;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import cn.itence.geo.common.error.BusinessException;
import cn.itence.geo.common.error.ErrorCode;

/** 提示词模板的结构校验：类型、渠道、正文与变量名。 */
final class PromptValidation {

    static final Set<String> TYPES = Set.of("TITLE", "TOPIC", "DESCRIPTION", "IMAGE", "CONTEXT");
    static final Set<String> CHANNELS = Set.of("ALL", "DOUYIN", "XIAOHONGSHU", "VIDEO_ACCOUNT");
    static final Set<String> STATUSES = Set.of("ACTIVE", "ARCHIVED");
    static final int NAME_MAX = 128;
    static final int BODY_MAX = 8000;
    static final int VARIABLE_MAX = 30;
    private static final Pattern VARIABLE = Pattern.compile("^[A-Za-z][A-Za-z0-9_]{0,31}$");

    private PromptValidation() {
    }

    static String name(String value) {
        if (value == null || value.isBlank()) {
            throw invalid("模板名称不能为空");
        }
        String trimmed = value.trim();
        if (trimmed.length() > NAME_MAX) {
            throw invalid("模板名称最长 " + NAME_MAX + " 个字符");
        }
        return trimmed;
    }

    static String type(String value) {
        return choice(value, TYPES, "模板类型");
    }

    static String channel(String value) {
        return value == null || value.isBlank() ? "ALL" : choice(value, CHANNELS, "适用渠道");
    }

    static String status(String value) {
        return value == null || value.isBlank() ? null : choice(value, STATUSES, "模板状态");
    }

    static String body(String value) {
        if (value == null || value.isBlank()) {
            throw invalid("模板正文不能为空");
        }
        String trimmed = value.trim();
        if (trimmed.length() > BODY_MAX) {
            throw invalid("模板正文最长 " + BODY_MAX + " 个字符");
        }
        return trimmed;
    }

    static List<String> variables(List<String> values) {
        if (values == null || values.isEmpty()) {
            return List.of();
        }
        Set<String> unique = new LinkedHashSet<>();
        for (String value : values) {
            if (value == null || value.isBlank()) {
                continue;
            }
            String trimmed = value.trim();
            if (!VARIABLE.matcher(trimmed).matches()) {
                throw invalid("变量名需为字母开头、仅含字母数字下划线（最长 32）: " + value);
            }
            unique.add(trimmed);
        }
        if (unique.size() > VARIABLE_MAX) {
            throw invalid("变量最多 " + VARIABLE_MAX + " 个");
        }
        return List.copyOf(unique);
    }

    private static String choice(String value, Set<String> allowed, String field) {
        if (value == null || value.isBlank()) {
            throw invalid(field + "不能为空");
        }
        String normalized = value.trim().toUpperCase();
        if (!allowed.contains(normalized)) {
            throw invalid(field + "取值不受支持: " + value);
        }
        return normalized;
    }

    private static BusinessException invalid(String message) {
        return new BusinessException(ErrorCode.VALIDATION_FAILED, message);
    }
}
