package cn.itence.geo.publishing;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * 排期展开：把计划时区下的本地时点展开成具体时点。
 * 纯函数，不做数据库访问；夏令时通过 {@link ZoneId#atZone} 解释，跳过不存在的本地时点。
 */
final class PlanExpansion {

    static final int MAX_SLOTS = 200;

    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm");

    private PlanExpansion() {
    }

    /** 返回计划时区下的本地时点，按时间升序。 */
    static List<LocalDateTime> slots(PlanSchedule schedule, ZoneId zone, Instant now) {
        String kind = schedule.kind();
        if ("IMMEDIATE".equals(kind)) {
            return List.of(LocalDateTime.ofInstant(now, zone).truncatedTo(ChronoUnit.MINUTES));
        }
        if ("SINGLE".equals(kind)) {
            return List.of(LocalDateTime.parse(schedule.scheduledAt()));
        }
        LocalDate start = LocalDate.parse(schedule.startDate());
        LocalDate end = LocalDate.parse(schedule.endDate());
        List<LocalDateTime> result = new ArrayList<>();
        if (schedule.dailyTimes() != null && !schedule.dailyTimes().isEmpty()) {
            for (LocalDate date = start; !date.isAfter(end); date = date.plusDays(1)) {
                for (String clock : schedule.dailyTimes()) {
                    result.add(date.atTime(LocalTime.parse(clock, CLOCK)));
                    if (result.size() > MAX_SLOTS) {
                        return result;
                    }
                }
            }
            return result;
        }
        LocalTime windowStart = LocalTime.parse(schedule.intervalStartTime(), CLOCK);
        LocalTime windowEnd = LocalTime.parse(schedule.intervalEndTime(), CLOCK);
        Duration interval = Duration.ofMinutes(schedule.intervalMinutes());
        for (LocalDate date = start; !date.isAfter(end); date = date.plusDays(1)) {
            LocalDateTime cursor = date.atTime(windowStart);
            LocalDateTime limit = date.atTime(windowEnd);
            while (cursor.isBefore(limit)) {
                result.add(cursor);
                if (result.size() > MAX_SLOTS) {
                    return result;
                }
                cursor = cursor.plus(interval);
            }
        }
        return result;
    }

    /** 夏令时跳过的本地时点直接跳过，避免同一墙上时间对应两个瞬间。 */
    static Instant toInstant(LocalDateTime local, ZoneId zone) {
        return local.atZone(zone).toInstant();
    }

    /** 同一账号两个时点的间距是否小于最小发布间隔；间距恰好等于间隔视为满足。未设置间隔（≤0）恒为不冲突。 */
    static boolean tooClose(Instant a, Instant b, int minIntervalMinutes) {
        return minIntervalMinutes > 0
                && Duration.between(a, b).abs().compareTo(Duration.ofMinutes(minIntervalMinutes)) < 0;
    }

    /** 同一计划内去重：本地时点唯一。 */
    static List<LocalDateTime> distinctSorted(List<LocalDateTime> slots) {
        return new ArrayList<>(new LinkedHashSet<>(slots)).stream().sorted().toList();
    }
}
