package cn.itence.geo.publishing;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * 终端配对码、设备凭据与版本比较的纯函数集合。
 * 配对码与凭据都只落库摘要：数据库泄露不等于可直接冒充设备。
 */
final class ExecutorCodes {

    /** 去掉易混淆字符（0/O、1/I）后的 32 字符表，便于人工读出配对码。 */
    private static final char[] ALPHABET = "ACDEFGHJKLMNPQRSTUVWXYZ23456789".toCharArray();
    private static final int PAIR_CODE_LENGTH = 8;
    private static final SecureRandom RANDOM = new SecureRandom();

    private ExecutorCodes() {
    }

    /** 生成 XXXX-XXXX 形式的配对码。 */
    static String newPairCode() {
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < PAIR_CODE_LENGTH; i++) {
            builder.append(ALPHABET[RANDOM.nextInt(ALPHABET.length)]);
            if (i == 3) {
                builder.append('-');
            }
        }
        return builder.toString();
    }

    /** 归一化人工录入的配对码：忽略大小写、空白与连字符。 */
    static String normalizePairCode(String raw) {
        if (raw == null) {
            return "";
        }
        StringBuilder builder = new StringBuilder();
        for (char c : raw.toCharArray()) {
            if (Character.isLetterOrDigit(c)) {
                builder.append(Character.toUpperCase(c));
            }
        }
        return builder.toString();
    }

    /** 设备凭据：32 字节随机数的 base64url（无填充），只在配对响应里返回一次。 */
    static String newDeviceToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /**
     * 归一化设备上报的版本号：只保留语义化版本可用字符，最长 32 个字符（与 executor_device.version 列宽一致）。
     * 设备上报属于不可信输入，超长或带分隔符的串直接落库会触发列宽错误。
     */
    static String sanitizeVersion(String raw) {
        if (raw == null) {
            return null;
        }
        StringBuilder builder = new StringBuilder();
        for (char c : raw.trim().toCharArray()) {
            boolean allowed = (Character.isLetterOrDigit(c) && c < 128) || c == '.' || c == '-' || c == '+' || c == '_';
            if (!allowed) {
                continue;
            }
            builder.append(c);
            if (builder.length() == 32) {
                break;
            }
        }
        return builder.length() == 0 ? null : builder.toString();
    }

    static String sha256(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest((value == null ? "" : value).getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                hex.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("当前运行环境缺少 SHA-256", ex);
        }
    }

    /**
     * 语义化版本比较：逐段比较数字，缺失段按 0 处理，后缀（-beta 等）忽略。
     * 版本缺失视为未知，按最低版本处理，由调用方决定是否要求升级。
     */
    static int compareVersion(String left, String right) {
        int[] a = splitVersion(left);
        int[] b = splitVersion(right);
        int length = Math.max(a.length, b.length);
        for (int i = 0; i < length; i++) {
            int x = i < a.length ? a[i] : 0;
            int y = i < b.length ? b[i] : 0;
            if (x != y) {
                return x < y ? -1 : 1;
            }
        }
        return 0;
    }

    static boolean isAtLeast(String version, String minimum) {
        return compareVersion(version, minimum) >= 0;
    }

    private static int[] splitVersion(String version) {
        if (version == null || version.isBlank()) {
            return new int[0];
        }
        String trimmed = version.trim();
        int suffix = trimmed.indexOf('-');
        if (suffix > 0) {
            trimmed = trimmed.substring(0, suffix);
        }
        String[] parts = trimmed.split("\\.");
        int[] numbers = new int[parts.length];
        for (int i = 0; i < parts.length; i++) {
            StringBuilder digits = new StringBuilder();
            for (char c : parts[i].toCharArray()) {
                if (!Character.isDigit(c)) {
                    break;
                }
                digits.append(c);
            }
            // 超过 9 位的数字段直接按上限处理：设备上报的版本号不可信，不能让解析异常冒到请求层
            numbers[i] = digits.length() == 0 ? 0
                    : digits.length() > 9 ? Integer.MAX_VALUE : Integer.parseInt(digits.toString());
        }
        return numbers;
    }
}
