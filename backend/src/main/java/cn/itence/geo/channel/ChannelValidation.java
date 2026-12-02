package cn.itence.geo.channel;

import java.util.List;
import java.util.Locale;
import java.util.Set;

import cn.itence.geo.common.error.BusinessException;
import cn.itence.geo.common.error.ErrorCode;

/** 账号与分组的字段规则：渠道枚举、标识归一、额度范围与成员数量。 */
final class ChannelValidation {

    static final Set<String> CHANNELS = Set.of("DOUYIN", "XIAOHONGSHU", "VIDEO_ACCOUNT");
    static final Set<String> AUTH_STATUSES = Set.of("ACTIVE", "PENDING", "EXPIRED", "REVOKED");
    static final Set<String> STATUSES = Set.of("ACTIVE", "ARCHIVED");
    static final int IDENTIFIER_MAX = 191;
    static final int DISPLAY_NAME_MAX = 128;
    static final int DAILY_LIMIT_MAX = 1000;
    static final int GROUP_MEMBERS_MAX = 200;

    private ChannelValidation() {
    }

    static String channel(String value) {
        return choice(value, CHANNELS, "渠道");
    }

    static String authStatus(String value) {
        return value == null || value.isBlank() ? null : choice(value, AUTH_STATUSES, "授权状态");
    }

    static String status(String value) {
        return value == null || value.isBlank() ? null : choice(value, STATUSES, "账号状态");
    }

    /** 归一账号标识：去空白、统一小写；主页地址去掉协议与末尾斜杠，便于等价账号复用。 */
    static String identifier(String value) {
        if (value == null || value.isBlank()) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "账号标识不能为空");
        }
        String trimmed = value.trim().toLowerCase(Locale.ROOT);
        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            trimmed = trimmed.replaceFirst("^https?://", "");
            trimmed = trimmed.replaceAll("/+$", "");
        }
        if (trimmed.isEmpty() || trimmed.length() > IDENTIFIER_MAX) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED,
                    "账号标识需为 1～" + IDENTIFIER_MAX + " 个字符");
        }
        return trimmed;
    }

    static String displayName(String value) {
        if (value == null || value.isBlank()) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "账号显示名不能为空");
        }
        String trimmed = value.trim();
        if (trimmed.length() > DISPLAY_NAME_MAX) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED,
                    "账号显示名最长 " + DISPLAY_NAME_MAX + " 个字符");
        }
        return trimmed;
    }

    static int dailyLimit(int value, int fallback) {
        int normalized = value <= 0 ? fallback : value;
        if (normalized < 0 || normalized > DAILY_LIMIT_MAX) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED,
                    "每日上限需在 0～" + DAILY_LIMIT_MAX + " 之间");
        }
        return normalized;
    }

    static String groupName(String value) {
        if (value == null || value.isBlank()) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "分组名称不能为空");
        }
        String trimmed = value.trim();
        if (trimmed.length() > 64) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "分组名称最长 64 个字符");
        }
        return trimmed;
    }

    static List<String> groupMembers(List<String> accountIds) {
        if (accountIds == null) {
            return List.of();
        }
        List<String> unique = accountIds.stream().filter(java.util.Objects::nonNull)
                .map(String::trim).filter(value -> !value.isEmpty()).distinct().toList();
        if (unique.size() > GROUP_MEMBERS_MAX) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED,
                    "单个分组最多 " + GROUP_MEMBERS_MAX + " 个账号");
        }
        return unique;
    }

    private static String choice(String value, Set<String> allowed, String field) {
        if (value == null || value.isBlank()) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, field + "不能为空");
        }
        String normalized = value.trim().toUpperCase(Locale.ROOT);
        if (!allowed.contains(normalized)) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED,
                    field + "取值不受支持: " + value + "，可选 " + String.join(" / ", new java.util.TreeSet<>(allowed)));
        }
        return normalized;
    }
}
