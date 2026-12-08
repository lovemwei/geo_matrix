package cn.itence.geo.publishing;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** 终端配对码与版本比较的纯函数规则（设计文档 §9.2）。 */
class ExecutorCodesTest {

    @Test
    void pairCodeUsesUnambiguousAlphabet() {
        for (int i = 0; i < 50; i++) {
            String code = ExecutorCodes.newPairCode();
            assertThat(code).matches("[ACDEFGHJKLMNPQRSTUVWXYZ23456789]{4}-[ACDEFGHJKLMNPQRSTUVWXYZ23456789]{4}");
            assertThat(ExecutorCodes.normalizePairCode(code)).hasSize(8).doesNotContainAnyWhitespaces();
        }
    }

    @Test
    void pairCodeNormalizationIgnoresCaseAndSeparators() {
        assertThat(ExecutorCodes.normalizePairCode(" abcd-efgh ")).isEqualTo("ABCDEFGH");
        assertThat(ExecutorCodes.normalizePairCode("ab cdefgh")).isEqualTo("ABCDEFGH");
        assertThat(ExecutorCodes.normalizePairCode(null)).isEmpty();
    }

    @Test
    void tokenHashIsStableHexDigest() {
        String token = ExecutorCodes.newDeviceToken();
        assertThat(token).hasSizeGreaterThan(40);
        assertThat(ExecutorCodes.sha256(token)).hasSize(64).matches("[0-9a-f]{64}");
        assertThat(ExecutorCodes.sha256(token)).isEqualTo(ExecutorCodes.sha256(token));
        assertThat(ExecutorCodes.sha256(token)).isNotEqualTo(ExecutorCodes.sha256(token + "x"));
    }

    @Test
    void versionSanitizerKeepsInputColumnSafe() {
        assertThat(ExecutorCodes.sanitizeVersion(" 1.2.3-beta.1 ")).isEqualTo("1.2.3-beta.1");
        assertThat(ExecutorCodes.sanitizeVersion("1.2.3 恶意")).isEqualTo("1.2.3");
        assertThat(ExecutorCodes.sanitizeVersion("v1.2.3; DROP TABLE")).isEqualTo("v1.2.3DROPTABLE");
        assertThat(ExecutorCodes.sanitizeVersion("8".repeat(80))).hasSize(32);
        assertThat(ExecutorCodes.sanitizeVersion("   ")).isNull();
        assertThat(ExecutorCodes.sanitizeVersion(null)).isNull();
    }

    @Test
    void versionComparisonToleratesAbsurdSegments() {
        // 设备上报的版本号不可信：超长数字段按上限处理，不能抛解析异常
        assertThat(ExecutorCodes.compareVersion("99999999999999999999.0", "1.0.0")).isPositive();
        assertThat(ExecutorCodes.isAtLeast("1.0.0.0.0.0.0.0.0.0.0", "1.0.0")).isTrue();
        assertThat(ExecutorCodes.isAtLeast("not-a-version", "1.0.0")).isFalse();
    }

    @Test
    void versionComparisonHandlesPaddingAndSuffix() {
        assertThat(ExecutorCodes.compareVersion("1.10.0", "1.9.9")).isPositive();
        assertThat(ExecutorCodes.compareVersion("1.0", "1.0.0")).isZero();
        assertThat(ExecutorCodes.compareVersion("2.0.0-beta.1", "2.0.0")).isZero();
        assertThat(ExecutorCodes.compareVersion(null, "1.0.0")).isNegative();
        assertThat(ExecutorCodes.isAtLeast("1.0.0", "1.0.0")).isTrue();
        assertThat(ExecutorCodes.isAtLeast("0.9.9", "1.0.0")).isFalse();
    }
}
