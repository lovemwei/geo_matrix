package cn.itence.geo.publishing;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * 计划排期规则。日期与时点均按计划时区解释，以本地字面值保存，避免夏令时换算歧义。
 *
 * <ul>
 *   <li>{@code IMMEDIATE}：确认时以服务端时间立即执行，无其他字段。</li>
 *   <li>{@code SINGLE}：单次定时，{@code scheduledAt} 为 {@code yyyy-MM-ddTHH:mm} 本地时间。</li>
 *   <li>{@code RECURRING}：周期，需给出起止日期，并二选一：每日时点或起止时间加间隔。</li>
 *   <li>{@code minIntervalMinutes}：每账号最小发布间隔，三种排期方式都适用；与 {@code intervalMinutes}
 *       （时点生成间隔）不是一回事——它约束的是同一账号相邻两条发布项的最小间距。</li>
 * </ul>
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record PlanSchedule(
        String kind,
        String scheduledAt,
        String startDate,
        String endDate,
        List<String> dailyTimes,
        Integer intervalMinutes,
        String intervalStartTime,
        String intervalEndTime,
        Integer minIntervalMinutes) {
}
