package cn.itence.geo.common.idempotency;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * 请求指纹：对多个字节片段做 SHA-256，片段间插入换行符分隔，避免拼接歧义。
 */
public final class RequestFingerprint {

    private static final byte[] SEPARATOR = {'\n'};

    private RequestFingerprint() {
    }

    public static String sha256Hex(byte[]... parts) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (int i = 0; i < parts.length; i++) {
                if (i > 0) {
                    digest.update(SEPARATOR);
                }
                if (parts[i] != null) {
                    digest.update(parts[i]);
                }
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException ex) {
            // JDK 必带 SHA-256；理论分支不成立
            throw new IllegalStateException(ex);
        }
    }

    public static byte[] utf8(String value) {
        return value == null ? new byte[0] : value.getBytes(StandardCharsets.UTF_8);
    }

    public static String forHttpRequest(String scope, String query, byte[] body) {
        return sha256Hex(utf8(scope), utf8(query), body);
    }
}
