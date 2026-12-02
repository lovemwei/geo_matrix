package cn.itence.geo.common.auth;

import java.security.SecureRandom;
import java.util.Base64;

/**
 * 不透明会话令牌：256 位随机数经 base64url 编码。明文只在登录响应中出现一次，
 * 落库前先做 SHA-256。
 */
public final class TokenGenerator {

    private static final SecureRandom RANDOM = new SecureRandom();

    private TokenGenerator() {
    }

    public static String newToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
