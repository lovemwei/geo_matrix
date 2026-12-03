package cn.itence.geo.channel;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import cn.itence.geo.common.error.BusinessException;
import cn.itence.geo.common.error.ErrorCode;

/**
 * 渠道令牌加密：令牌不落明文，使用 AES-256-GCM 加密后以 base64 存储引用。
 * 密钥由 geo.channel.token-secret 经 SHA-256 派生（固定 32 字节，不截断、不补零）；
 * 未配置时直接返回配置错误，避免误用不安全的默认密钥。
 * 密文格式：base64(iv[12] || ciphertext || tag[16])。
 */
@Component
public class ChannelTokenCipher {

    private static final int IV_LENGTH = 12;
    private static final int TAG_BITS = 128;

    private final SecureRandom random = new SecureRandom();

    @Value("${geo.channel.token-secret:}")
    private String tokenSecret;

    public String encrypt(String plaintext) {
        if (plaintext == null) {
            return null;
        }
        SecretKeySpec key = key();
        try {
            byte[] iv = new byte[IV_LENGTH];
            random.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
            byte[] cipherText = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            byte[] combined = new byte[iv.length + cipherText.length];
            System.arraycopy(iv, 0, combined, 0, iv.length);
            System.arraycopy(cipherText, 0, combined, iv.length, cipherText.length);
            return Base64.getEncoder().encodeToString(combined);
        } catch (Exception ex) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "令牌加密失败");
        }
    }

    public String decrypt(String stored) {
        if (stored == null || stored.isBlank()) {
            return null;
        }
        SecretKeySpec key = key();
        byte[] combined;
        try {
            combined = Base64.getDecoder().decode(stored);
        } catch (IllegalArgumentException ex) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "令牌引用不是合法的 base64");
        }
        if (combined.length <= IV_LENGTH) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "令牌引用长度不合法，可能已被截断");
        }
        try {
            byte[] iv = new byte[IV_LENGTH];
            System.arraycopy(combined, 0, iv, 0, IV_LENGTH);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
            byte[] plain = cipher.doFinal(combined, IV_LENGTH, combined.length - IV_LENGTH);
            return new String(plain, StandardCharsets.UTF_8);
        } catch (Exception ex) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "令牌解密失败");
        }
    }

    /** 密钥派生：SHA-256(secret) → AES-256，长度固定，任意长度密钥都不会被截断或补零。 */
    private SecretKeySpec key() {
        if (tokenSecret == null || tokenSecret.isBlank()) {
            throw new BusinessException(ErrorCode.CHANNEL_NOT_CONFIGURED,
                    "未配置 geo.channel.token-secret，无法加密渠道令牌");
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(tokenSecret.getBytes(StandardCharsets.UTF_8));
            return new SecretKeySpec(digest, "AES");
        } catch (NoSuchAlgorithmException ex) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "当前运行环境不支持 SHA-256");
        }
    }
}
