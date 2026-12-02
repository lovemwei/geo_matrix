package cn.itence.geo.channel;

import java.time.LocalDate;

/** 额度桶视图：日界按租户时区，读取时惰性重置。 */
public record QuotaBucket(int dailyLimit, int used, int remaining, LocalDate quotaDate, String timezone) {
}
