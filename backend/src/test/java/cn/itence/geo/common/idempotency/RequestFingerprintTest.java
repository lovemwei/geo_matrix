package cn.itence.geo.common.idempotency;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class RequestFingerprintTest {

    @Test
    void sameInputGivesSameHash() {
        byte[] first = RequestFingerprint.utf8("POST /api/v1/demo");
        byte[] second = RequestFingerprint.utf8("{\"a\":1}");
        assertThat(RequestFingerprint.sha256Hex(first, second))
                .isEqualTo(RequestFingerprint.sha256Hex(first, second))
                .hasSize(64);
    }

    @Test
    void differentBodyChangesHash() {
        byte[] scope = RequestFingerprint.utf8("POST /api/v1/demo");
        assertThat(RequestFingerprint.sha256Hex(scope, RequestFingerprint.utf8("{\"a\":1}")))
                .isNotEqualTo(RequestFingerprint.sha256Hex(scope, RequestFingerprint.utf8("{\"a\":2}")));
    }

    @Test
    void separatorPreventsConcatenationAmbiguity() {
        // "ab"+"c" 与 "a"+"bc" 不得产生同一指纹
        assertThat(RequestFingerprint.sha256Hex(RequestFingerprint.utf8("ab"), RequestFingerprint.utf8("c")))
                .isNotEqualTo(RequestFingerprint.sha256Hex(RequestFingerprint.utf8("a"), RequestFingerprint.utf8("bc")));
    }

    @Test
    void nullQueryTreatedAsEmpty() {
        byte[] scope = RequestFingerprint.utf8("POST /api/v1/demo");
        assertThat(RequestFingerprint.sha256Hex(scope, RequestFingerprint.utf8(null)))
                .isEqualTo(RequestFingerprint.sha256Hex(scope, new byte[0]));
    }
}
