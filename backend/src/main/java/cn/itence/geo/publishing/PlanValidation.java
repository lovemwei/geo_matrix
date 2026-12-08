package cn.itence.geo.publishing;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;

import cn.itence.geo.common.error.BusinessException;
import cn.itence.geo.common.error.ErrorCode;

/**
 * 计划草稿的规则校验：只做与渠道无关的结构校验，渠道规格与容量在预览与确认阶段判定。
 * 全部为纯函数，便于单元测试；校验失败统一抛 {@link ErrorCode#VALIDATION_FAILED}。
 */
final class PlanValidation {

    static final Set<String> PURPOSES = Set.of("TRIAL", "PRODUCTION");
    static final Set<String> CONTENT_TYPES = Set.of("IMAGE_POST", "VIDEO");
    static final Set<String> MODES = Set.of("SERVER_ON_DUE", "PLATFORM_NATIVE", "TERMINAL", "MANUAL");
    static final Set<String> MEDIA_REUSE = Set.of("NO_REUSE_IN_PLAN", "REUSE_WITHIN_ACCOUNT", "REUSE_ALLOWED");

    /** 每条配图数默认值（教程预设 4 张）；上限待平台规格确认前先按保守值校验。 */
    static final int DEFAULT_IMAGES_PER_POST = 4;
    static final int MAX_IMAGES_PER_POST = 18;
    static final int MAX_ACCOUNTS = 50;
    static final int MAX_CONTENTS = 200;
    static final int MAX_DAILY_TIMES = 24;
    static final int MIN_INTERVAL_MINUTES = 15;
    static final int MAX_INTERVAL_MINUTES = 1440;
    /** 每账号最小发布间隔的取值范围：下限 1 分钟，避免小数或 0 被当成"已设置"。 */
    static final int MAX_MIN_PUBLISH_INTERVAL_MINUTES = 1440;
    static final int MAX_SPAN_DAYS = 366;

    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm");
    private static final DateTimeFormatter CLOCK_LOOSE = DateTimeFormatter.ofPattern("H:mm");

    private PlanValidation() {
    }

    static String requireChoice(String value, Set<String> allowed, String field, String defaultValue) {
        if (value == null || value.isBlank()) {
            if (defaultValue == null) {
                throw invalid(field + " 不能为空");
            }
            return defaultValue;
        }
        String normalized = value.trim().toUpperCase(Locale.ROOT);
        if (!allowed.contains(normalized)) {
            throw invalid(field + " 取值不受支持: " + value + "，可选 " + String.join(" / ", new TreeSet<>(allowed)));
        }
        return normalized;
    }

    static String requireTimezone(String timezone) {
        if (timezone == null || timezone.isBlank()) {
            throw invalid("计划时区不能为空");
        }
        String trimmed = timezone.trim();
        // 只接受具名 IANA 时区：ZoneId.of 还会接受 UTC+8、+08:00 这类偏移量，
        // 而计划需要能跨夏令时按地区解释本地时点，偏移量会在夏令时切换后出错。
        if (!ZoneId.getAvailableZoneIds().contains(trimmed)) {
            throw invalid("计划时区需为具名 IANA 时区（如 Asia/Shanghai）: " + timezone);
        }
        return trimmed;
    }

    static String requireName(String name) {
        if (name == null || name.isBlank()) {
            throw invalid("任务名不能为空");
        }
        String trimmed = name.trim();
        if (trimmed.length() > 128) {
            throw invalid("任务名最长 128 个字符");
        }
        return trimmed;
    }

    /** 排期规则归一：补齐默认值、统一格式、排序去重，返回可入库的快照。 */
    static PlanSchedule normalizeSchedule(PlanSchedule input) {
        if (input == null) {
            return new PlanSchedule("IMMEDIATE", null, null, null, null, null, null, null, null);
        }
        String kind = requireChoice(input.kind(), Set.of("IMMEDIATE", "SINGLE", "RECURRING"), "排期方式", "IMMEDIATE");
        Integer minInterval = requireMinPublishInterval(input.minIntervalMinutes());
        switch (kind) {
            case "IMMEDIATE":
                return new PlanSchedule("IMMEDIATE", null, null, null, null, null, null, null, minInterval);
            case "SINGLE":
                return new PlanSchedule("SINGLE", parseLocalDateTime(input.scheduledAt()).toString(),
                        null, null, null, null, null, null, minInterval);
            default:
                return normalizeRecurring(input, minInterval);
        }
    }

    private static PlanSchedule normalizeRecurring(PlanSchedule input, Integer minInterval) {
        LocalDate start = parseDate("周期开始日期", input.startDate());
        LocalDate end = parseDate("周期结束日期", input.endDate());
        if (end.isBefore(start)) {
            throw invalid("周期结束日期不能早于开始日期");
        }
        if (ChronoUnit.DAYS.between(start, end) > MAX_SPAN_DAYS) {
            throw invalid("计划跨度最长 " + MAX_SPAN_DAYS + " 天，更长的排期请拆成多个计划");
        }
        boolean hasDailyTimes = input.dailyTimes() != null && !input.dailyTimes().isEmpty();
        boolean hasInterval = input.intervalMinutes() != null;
        if (hasDailyTimes == hasInterval) {
            throw invalid("周期排期需二选一：每日时点，或起止时间加间隔");
        }
        if (hasDailyTimes) {
            List<String> times = normalizeDailyTimes(input.dailyTimes());
            return new PlanSchedule("RECURRING", null, start.toString(), end.toString(),
                    times, null, null, null, minInterval);
        }
        int interval = input.intervalMinutes();
        if (interval < MIN_INTERVAL_MINUTES || interval > MAX_INTERVAL_MINUTES) {
            throw invalid("间隔需在 " + MIN_INTERVAL_MINUTES + " 到 " + MAX_INTERVAL_MINUTES + " 分钟之间");
        }
        LocalTime windowStart = parseClock("间隔起始时间", input.intervalStartTime());
        LocalTime windowEnd = parseClock("间隔结束时间", input.intervalEndTime());
        if (!windowEnd.isAfter(windowStart)) {
            throw invalid("间隔结束时间需晚于起始时间");
        }
        long windowMinutes = ChronoUnit.MINUTES.between(windowStart, windowEnd);
        if (windowMinutes < interval) {
            throw invalid("起止窗口 " + windowMinutes + " 分钟小于间隔 " + interval + " 分钟，展开后没有可用时点");
        }
        return new PlanSchedule("RECURRING", null, start.toString(), end.toString(), null,
                interval, windowStart.format(CLOCK), windowEnd.format(CLOCK), minInterval);
    }

    /** 每账号最小发布间隔：留空表示不限制；填写时须为 1～1440 的整数分钟。 */
    static Integer requireMinPublishInterval(Integer minutes) {
        if (minutes == null) {
            return null;
        }
        if (minutes < 1 || minutes > MAX_MIN_PUBLISH_INTERVAL_MINUTES) {
            throw invalid("每账号最小发布间隔需在 1 到 " + MAX_MIN_PUBLISH_INTERVAL_MINUTES + " 分钟之间，留空表示不限制");
        }
        return minutes;
    }

    /** 每日时点：格式允许 9:00 与 09:00，排序去重后回写 HH:mm；重复时点视为输入错误。 */
    static List<String> normalizeDailyTimes(List<String> dailyTimes) {
        if (dailyTimes.size() > MAX_DAILY_TIMES) {
            throw invalid("每日时点最多 " + MAX_DAILY_TIMES + " 个");
        }
        Set<String> unique = new LinkedHashSet<>();
        TreeSet<String> sorted = new TreeSet<>();
        for (String raw : dailyTimes) {
            String normalized = parseClock("每日时点", raw).format(CLOCK);
            if (!unique.add(normalized)) {
                throw invalid("每日时点重复: " + normalized);
            }
            sorted.add(normalized);
        }
        return new ArrayList<>(sorted);
    }

    /** 候选选择归一：配图数与去重策略补默认值，账号与内容 ID 去重并限制数量。 */
    static PlanSelection normalizeSelection(String contentType, String purpose, PlanSelection input) {
        PlanSelection source = input == null
                ? new PlanSelection(null, null, null, null, null, null, null, null, null)
                : input;
        List<String> accountIds = normalizeIds(source.accountIds(), MAX_ACCOUNTS, "账号");
        List<String> contentIds = normalizeIds(source.contentIds(), MAX_CONTENTS, "稿件");
        String mediaReuse = requireChoice(source.mediaReuse(), MEDIA_REUSE, "去重策略", "NO_REUSE_IN_PLAN");
        Integer imagesPerPost = null;
        if ("IMAGE_POST".equals(contentType)) {
            int images = source.imagesPerPost() == null ? DEFAULT_IMAGES_PER_POST : source.imagesPerPost();
            if (images < 1 || images > MAX_IMAGES_PER_POST) {
                throw invalid("每条配图数需在 1 到 " + MAX_IMAGES_PER_POST + " 之间");
            }
            imagesPerPost = images;
        } else if (source.imagesPerPost() != null && source.imagesPerPost() != 0) {
            throw invalid("视频计划的图文配图数不适用，请留空");
        }
        if ("TRIAL".equals(purpose) && accountIds.size() > 1) {
            throw invalid("试发计划只能选择一个账号");
        }
        return new PlanSelection(blankToNull(source.accountGroupId()), accountIds,
                blankToNull(source.mediaGroupId()), blankToNull(source.titleGroupId()),
                blankToNull(source.topicGroupId()), blankToNull(source.descriptionGroupId()),
                imagesPerPost, mediaReuse, contentIds);
    }

    private static List<String> normalizeIds(List<String> ids, int max, String label) {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        List<String> unique = new ArrayList<>(new LinkedHashSet<>(ids));
        if (unique.size() > max) {
            throw invalid(label + "数量最多 " + max + " 个");
        }
        for (String id : unique) {
            if (id == null || id.isBlank() || id.length() > 64) {
                throw invalid(label + "标识不合法: " + id);
            }
        }
        return unique;
    }

    private static LocalDateTime parseLocalDateTime(String value) {
        if (value == null || value.isBlank()) {
            throw invalid("单次定时需要指定执行时间");
        }
        try {
            return LocalDateTime.parse(value.trim());
        } catch (DateTimeParseException ex) {
            throw invalid("执行时间格式应为 yyyy-MM-ddTHH:mm（计划时区的本地时间）: " + value);
        }
    }

    private static LocalDate parseDate(String field, String value) {
        if (value == null || value.isBlank()) {
            throw invalid(field + "不能为空");
        }
        try {
            return LocalDate.parse(value.trim());
        } catch (DateTimeParseException ex) {
            throw invalid(field + "格式应为 yyyy-MM-dd: " + value);
        }
    }

    private static LocalTime parseClock(String field, String value) {
        if (value == null || value.isBlank()) {
            throw invalid(field + "不能为空");
        }
        String trimmed = value.trim();
        try {
            return LocalTime.parse(trimmed, CLOCK);
        } catch (DateTimeParseException first) {
            try {
                return LocalTime.parse(trimmed, CLOCK_LOOSE);
            } catch (DateTimeParseException second) {
                throw invalid(field + "格式应为 HH:mm: " + value);
            }
        }
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static BusinessException invalid(String message) {
        return new BusinessException(ErrorCode.VALIDATION_FAILED, message);
    }
}
