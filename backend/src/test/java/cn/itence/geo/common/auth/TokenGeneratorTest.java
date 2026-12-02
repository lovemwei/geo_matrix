package cn.itence.geo.common.auth;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashSet;
import java.util.Set;

import org.junit.jupiter.api.Test;

import cn.itence.geo.common.idempotency.RequestFingerprint;

class TokenGeneratorTest {

    @Test
    void tokenIsUrlSafeAndSufficientlyLong() {
        String token = TokenGenerator.newToken();
        // 32 字节 base64url 无填充 = 43 字符
        assertThat(token).hasSize(43).matches("^[A-Za-z0-9_-]+$");
    }

    @Test
    void tokensAreUnique() {
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < 1000; i++) {
            seen.add(TokenGenerator.newToken());
        }
        assertThat(seen).hasSize(1000);
    }

    @Test
    void tokenHashIsStableSha256() {
        String token = TokenGenerator.newToken();
        String hash = RequestFingerprint.sha256Hex(RequestFingerprint.utf8(token));
        assertThat(hash).hasSize(64)
                .isEqualTo(RequestFingerprint.sha256Hex(RequestFingerprint.utf8(token)));
    }
}
