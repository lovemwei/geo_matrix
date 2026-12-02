package cn.itence.geo.channel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.junit.jupiter.api.Test;

import cn.itence.geo.common.error.BusinessException;
import cn.itence.geo.common.error.ErrorCode;

/** 账号标识归一、渠道枚举与额度范围的边界。 */
class ChannelValidationTest {

    @Test
    void identifierIsNormalizedForEquivalentAccounts() {
        assertThat(ChannelValidation.identifier("  DouYin_123 ")).isEqualTo("douyin_123");
        assertThat(ChannelValidation.identifier("https://www.douyin.com/user/abc/"))
                .isEqualTo("www.douyin.com/user/abc");
        assertThat(ChannelValidation.identifier("www.douyin.com/user/abc"))
                .isEqualTo("www.douyin.com/user/abc");
    }

    @Test
    void identifierRejectsBlankAndOversized() {
        assertThatThrownBy(() -> ChannelValidation.identifier("   "))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getErrorCode())
                .isEqualTo(ErrorCode.VALIDATION_FAILED);
        assertThatThrownBy(() -> ChannelValidation.identifier("a".repeat(200)))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    void channelAndStatusAreEnumerated() {
        assertThat(ChannelValidation.channel("douyin")).isEqualTo("DOUYIN");
        assertThat(ChannelValidation.authStatus("EXPIRED")).isEqualTo("EXPIRED");
        assertThatThrownBy(() -> ChannelValidation.channel("WEIBO")).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> ChannelValidation.authStatus("OK")).isInstanceOf(BusinessException.class);
    }

    @Test
    void dailyLimitFallsBackAndCaps() {
        assertThat(ChannelValidation.dailyLimit(0, 20)).isEqualTo(20);
        assertThat(ChannelValidation.dailyLimit(5, 20)).isEqualTo(5);
        assertThatThrownBy(() -> ChannelValidation.dailyLimit(5000, 20)).isInstanceOf(BusinessException.class);
    }

    @Test
    void groupMembersAreDedupedAndBounded() {
        assertThat(ChannelValidation.groupMembers(List.of("a", "a", "b"))).containsExactly("a", "b");
        assertThat(ChannelValidation.groupMembers(null)).isEmpty();
    }
}
