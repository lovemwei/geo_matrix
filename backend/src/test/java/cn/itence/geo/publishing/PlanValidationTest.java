package cn.itence.geo.publishing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.junit.jupiter.api.Test;

import cn.itence.geo.common.error.BusinessException;
import cn.itence.geo.common.error.ErrorCode;

/** 计划草稿规则：排期展开前必须先通过的结构校验。 */
class PlanValidationTest {

    @Test
    void timezoneMustBeIanaId() {
        assertThat(PlanValidation.requireTimezone("Asia/Shanghai")).isEqualTo("Asia/Shanghai");
        assertThatThrownBy(() -> PlanValidation.requireTimezone("UTC+8"))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getErrorCode())
                .isEqualTo(ErrorCode.VALIDATION_FAILED);
    }

    @Test
    void defaultScheduleIsImmediate() {
        PlanSchedule schedule = PlanValidation.normalizeSchedule(null);
        assertThat(schedule.kind()).isEqualTo("IMMEDIATE");
        assertThat(schedule.startDate()).isNull();
        assertThat(schedule.minIntervalMinutes()).isNull();
    }

    @Test
    void singleScheduleKeepsLocalTimeLiteral() {
        PlanSchedule schedule = PlanValidation.normalizeSchedule(
                new PlanSchedule("SINGLE", "2026-12-03T09:30", null, null, null, null, null, null, null));
        assertThat(schedule.kind()).isEqualTo("SINGLE");
        assertThat(schedule.scheduledAt()).isEqualTo("2026-12-03T09:30");
    }

    @Test
    void singleScheduleRequiresTime() {
        assertThatThrownBy(() -> PlanValidation.normalizeSchedule(
                new PlanSchedule("SINGLE", null, null, null, null, null, null, null, null)))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("单次定时");
    }

    @Test
    void minPublishIntervalAppliesToEveryScheduleKind() {
        assertThat(PlanValidation.normalizeSchedule(
                new PlanSchedule("SINGLE", "2026-12-03T09:30", null, null, null, null, null, null, 30))
                .minIntervalMinutes()).isEqualTo(30);
        assertThat(PlanValidation.normalizeSchedule(
                new PlanSchedule("IMMEDIATE", null, null, null, null, null, null, null, 45))
                .minIntervalMinutes()).isEqualTo(45);
        assertThat(PlanValidation.normalizeSchedule(new PlanSchedule("RECURRING", null,
                "2026-12-03", "2026-12-05", List.of("16:00", "9:00"), null, null, null, 20))
                .minIntervalMinutes()).isEqualTo(20);
        assertThat(PlanValidation.normalizeSchedule(
                new PlanSchedule("RECURRING", null, "2026-12-03", "2026-12-05", null, 240, "09:00", "17:00", 60))
                .minIntervalMinutes()).isEqualTo(60);
    }

    @Test
    void minPublishIntervalRejectsOutOfRange() {
        assertThatThrownBy(() -> PlanValidation.normalizeSchedule(
                new PlanSchedule("SINGLE", "2026-12-03T09:30", null, null, null, null, null, null, 0)))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("每账号最小发布间隔");
        assertThatThrownBy(() -> PlanValidation.normalizeSchedule(
                new PlanSchedule("SINGLE", "2026-12-03T09:30", null, null, null, null, null, null, 1441)))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("每账号最小发布间隔");
    }

    @Test
    void recurringDailyTimesAreSortedAndDeduplicated() {
        PlanSchedule schedule = PlanValidation.normalizeSchedule(new PlanSchedule("RECURRING", null,
                "2026-12-03", "2026-12-05", List.of("16:00", "9:00"), null, null, null, null));
        assertThat(schedule.dailyTimes()).containsExactly("09:00", "16:00");
        assertThat(schedule.intervalMinutes()).isNull();
    }

    @Test
    void duplicateDailyTimeIsRejected() {
        assertThatThrownBy(() -> PlanValidation.normalizeSchedule(new PlanSchedule("RECURRING", null,
                "2026-12-03", "2026-12-03", List.of("09:00", "9:00"), null, null, null, null)))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("重复");
    }

    @Test
    void recurringRequiresEitherDailyTimesOrInterval() {
        assertThatThrownBy(() -> PlanValidation.normalizeSchedule(new PlanSchedule("RECURRING", null,
                "2026-12-03", "2026-12-03", null, null, null, null, null)))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("二选一");
        assertThatThrownBy(() -> PlanValidation.normalizeSchedule(new PlanSchedule("RECURRING", null,
                "2026-12-03", "2026-12-03", List.of("09:00"), 60, "08:00", "20:00", null)))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("二选一");
    }

    @Test
    void intervalWindowMustFitAtLeastOneSlot() {
        assertThatThrownBy(() -> PlanValidation.normalizeSchedule(new PlanSchedule("RECURRING", null,
                "2026-12-03", "2026-12-03", null, 240, "09:00", "11:00", null)))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("没有可用时点");
    }

    @Test
    void endDateCannotPrecedeStartDate() {
        assertThatThrownBy(() -> PlanValidation.normalizeSchedule(new PlanSchedule("RECURRING", null,
                "2026-12-05", "2026-12-03", List.of("09:00"), null, null, null, null)))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("不能早于");
    }

    @Test
    void imagePostDefaultsToFourImagesAndNoReuseInPlan() {
        PlanSelection selection = PlanValidation.normalizeSelection("IMAGE_POST", "PRODUCTION",
                new PlanSelection(null, null, null, null, null, null, null, null, null));
        assertThat(selection.imagesPerPost()).isEqualTo(4);
        assertThat(selection.mediaReuse()).isEqualTo("NO_REUSE_IN_PLAN");
        assertThat(selection.accountIds()).isEmpty();
    }

    @Test
    void videoPlanRejectsImageCount() {
        assertThatThrownBy(() -> PlanValidation.normalizeSelection("VIDEO", "PRODUCTION",
                new PlanSelection(null, null, null, null, null, null, 4, null, null)))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("视频计划");
    }

    @Test
    void trialPlanAllowsOnlyOneAccount() {
        assertThatThrownBy(() -> PlanValidation.normalizeSelection("IMAGE_POST", "TRIAL",
                new PlanSelection(null, List.of("a1", "a2"), null, null, null, null, 4, null, null)))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("试发计划");
    }

    @Test
    void duplicateAccountsCollapse() {
        PlanSelection selection = PlanValidation.normalizeSelection("IMAGE_POST", "PRODUCTION",
                new PlanSelection("group-1", List.of("a1", "a1", "a2"), null, null, null, null, 3,
                        "REUSE_WITHIN_ACCOUNT", List.of("c1", "c1")));
        assertThat(selection.accountIds()).containsExactly("a1", "a2");
        assertThat(selection.contentIds()).containsExactly("c1");
        assertThat(selection.mediaReuse()).isEqualTo("REUSE_WITHIN_ACCOUNT");
    }

    @Test
    void unsupportedModeIsRejected() {
        assertThatThrownBy(() -> PlanValidation.requireChoice("AUTO", PlanValidation.MODES, "执行方式", null))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("执行方式");
    }
}
