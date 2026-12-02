package cn.itence.geo.common.auth;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class PasswordHasherTest {

    private final PasswordHasher hasher = new PasswordHasher();

    @Test
    void hashMatchesRawPassword() {
        String hash = hasher.hash("pass-12345678");
        assertThat(hash).startsWith("$2").isNotEqualTo("pass-12345678");
        assertThat(hasher.matches("pass-12345678", hash)).isTrue();
        assertThat(hasher.matches("wrong-password", hash)).isFalse();
    }

    @Test
    void samePasswordProducesDifferentHashes() {
        assertThat(hasher.hash("pass-12345678"))
                .isNotEqualTo(hasher.hash("pass-12345678"));
    }
}
