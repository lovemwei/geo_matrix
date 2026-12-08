package cn.itence.geo.publishing;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

import org.junit.jupiter.api.Test;

/** 排期展开：单次、每日时点、间隔窗口与上限；以及每账号最小发布间隔的间距判定。 */
class PlanExpansionTest {

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    @Test
    void immediateUsesNowTruncatedToMinute() {
        Instant now = Instant.parse("2026-12-01T08:30:45Z");
        List<LocalDateTime> slots = PlanExpansion.slots(
                new PlanSchedule("IMMEDIATE", null, null, null, null, null, null, null, null), ZONE, now);
        assertThat(slots).containsExactly(LocalDateTime.of(2026, 12, 1, 16, 30));
    }

    @Test
    void singleUsesLiteralLocalTime() {
        List<LocalDateTime> slots = PlanExpansion.slots(
                new PlanSchedule("SINGLE", "2026-12-05T09:15", null, null, null, null, null, null, null),
                ZONE, Instant.now());
        assertThat(slots).containsExactly(LocalDateTime.of(2026, 12, 5, 9, 15));
        assertThat(PlanExpansion.toInstant(slots.get(0), ZONE))
                .isEqualTo(Instant.parse("2026-12-05T01:15:00Z"));
    }

    @Test
    void recurringDailyTimesExpandAcrossDays() {
        List<LocalDateTime> slots = PlanExpansion.slots(
                new PlanSchedule("RECURRING", null, "2026-12-01", "2026-12-03",
                        List.of("09:00", "18:30"), null, null, null, null), ZONE, Instant.now());
        assertThat(slots).hasSize(6);
        assertThat(slots.get(0)).isEqualTo(LocalDateTime.of(2026, 12, 1, 9, 0));
        assertThat(slots.get(5)).isEqualTo(LocalDateTime.of(2026, 12, 3, 18, 30));
    }

    @Test
    void intervalWindowExpandsWithinBounds() {
        List<LocalDateTime> slots = PlanExpansion.slots(
                new PlanSchedule("RECURRING", null, "2026-12-01", "2026-12-01", null, 240, "09:00", "17:00", null),
                ZONE, Instant.now());
        assertThat(slots).containsExactly(
                LocalDateTime.of(2026, 12, 1, 9, 0),
                LocalDateTime.of(2026, 12, 1, 13, 0));
    }

    @Test
    void expansionIsCapped() {
        List<LocalDateTime> slots = PlanExpansion.slots(
                new PlanSchedule("RECURRING", null, "2026-01-01", "2026-12-31",
                        List.of("09:00", "10:00", "11:00"), null, null, null, null), ZONE, Instant.now());
        assertThat(slots).hasSize(PlanExpansion.MAX_SLOTS + 1);
    }

    @Test
    void distinctSortedDropsDuplicates() {
        List<LocalDateTime> slots = PlanExpansion.distinctSorted(List.of(
                LocalDateTime.of(2026, 12, 1, 10, 0),
                LocalDateTime.of(2026, 12, 1, 10, 0),
                LocalDateTime.of(2026, 12, 1, 9, 0)));
        assertThat(slots).containsExactly(
                LocalDateTime.of(2026, 12, 1, 9, 0),
                LocalDateTime.of(2026, 12, 1, 10, 0));
    }

    @Test
    void tooCloseIsSymmetricAndBoundaryInclusive() {
        Instant base = Instant.parse("2026-12-08T02:00:00Z");
        assertThat(PlanExpansion.tooClose(base, base.plusSeconds(14 * 60), 15)).isTrue();
        assertThat(PlanExpansion.tooClose(base.plusSeconds(14 * 60), base, 15)).isTrue();
        // 间距恰好等于最小间隔：允许
        assertThat(PlanExpansion.tooClose(base, base.plusSeconds(15 * 60), 15)).isFalse();
        assertThat(PlanExpansion.tooClose(base, base.plusSeconds(16 * 60), 15)).isFalse();
    }

    @Test
    void tooCloseIgnoresWhenIntervalNotSet() {
        Instant base = Instant.parse("2026-12-08T02:00:00Z");
        assertThat(PlanExpansion.tooClose(base, base.plusSeconds(30), 0)).isFalse();
        assertThat(PlanExpansion.tooClose(base, base, 0)).isFalse();
    }
}
