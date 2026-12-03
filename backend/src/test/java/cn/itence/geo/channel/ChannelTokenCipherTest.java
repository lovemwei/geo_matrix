package cn.itence.geo.channel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Base64;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import cn.itence.geo.common.error.BusinessException;

/** 令牌加密：AES-256-GCM 往返、随机 IV、密钥派生与错误路径。 */
class ChannelTokenCipherTest {

    private ChannelTokenCipher cipher(String secret) {
        ChannelTokenCipher cipher = new ChannelTokenCipher();
        ReflectionTestUtils.setField(cipher, "tokenSecret", secret);
        return cipher;
    }

    @Test
    void encryptsAndDecryptsWithRandomIv() {
        ChannelTokenCipher cipher = cipher("integration-test-token-secret");
        String first = cipher.encrypt("stub-token-abc123");
        String second = cipher.encrypt("stub-token-abc123");
        assertThat(first).isNotEqualTo(second);
        assertThat(first).doesNotContain("stub-token");
        assertThat(cipher.decrypt(first)).isEqualTo("stub-token-abc123");
    }

    @Test
    void keyIsNotTruncatedOrZeroPadded() {
        ChannelTokenCipher longSecret = cipher("0123456789abcdef-extra-entropy");
        ChannelTokenCipher prefixSecret = cipher("0123456789abcdef");
        String stored = longSecret.encrypt("token");
        assertThatThrownBy(() -> prefixSecret.decrypt(stored)).isInstanceOf(BusinessException.class);
    }

    @Test
    void missingSecretIsAConfigurationError() {
        ChannelTokenCipher cipher = cipher("");
        assertThatThrownBy(() -> cipher.encrypt("token"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("token-secret");
        assertThatThrownBy(() -> cipher.decrypt("Y2lwaGVy"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("token-secret");
    }

    @Test
    void tamperedPayloadIsRejected() {
        ChannelTokenCipher cipher = cipher("integration-test-token-secret");
        byte[] raw = Base64.getDecoder().decode(cipher.encrypt("token"));
        raw[raw.length - 1] ^= 0x01;
        String tampered = Base64.getEncoder().encodeToString(raw);
        assertThatThrownBy(() -> cipher.decrypt(tampered))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("解密失败");
    }

    @Test
    void malformedOrTruncatedPayloadIsRejected() {
        ChannelTokenCipher cipher = cipher("integration-test-token-secret");
        assertThatThrownBy(() -> cipher.decrypt("not-base64!!")).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> cipher.decrypt(Base64.getEncoder().encodeToString(new byte[4])))
                .isInstanceOf(BusinessException.class);
    }
}
