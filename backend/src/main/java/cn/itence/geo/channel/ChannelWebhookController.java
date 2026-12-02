package cn.itence.geo.channel;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import cn.itence.geo.common.error.BusinessException;
import cn.itence.geo.common.error.ErrorCode;

/**
 * 渠道回调接收（设计文档 §10）：验签、按稳定事件标识去重后落库，供恢复演练与 Worker 重放。
 * 重复与乱序回调只落一次；归并由重放或 Worker 异步处理。
 */
@RestController
@RequestMapping("/api/v1/webhooks")
public class ChannelWebhookController {

    private final ChannelEventRepository events;
    private final ChannelRepository channels;
    private final ObjectMapper objectMapper;

    @Value("${geo.channel.webhook-secret:}")
    private String webhookSecret;

    public ChannelWebhookController(ChannelEventRepository events, ChannelRepository channels,
                                    ObjectMapper objectMapper) {
        this.events = events;
        this.channels = channels;
        this.objectMapper = objectMapper;
    }

    @PostMapping("/channels/{channel}")
    public Map<String, Object> receive(@PathVariable String channel, @RequestBody String raw,
                                       @RequestHeader(value = "X-Signature", required = false) String signature) {
        verifySignature(raw, signature);
        JsonNode payload = parse(raw);
        String eventId = firstNonBlank(text(payload, "eventId"), text(payload, "event_id"));
        String itemId = firstNonBlank(text(payload, "itemId"), text(payload, "item_id"));
        String businessKey = text(payload, "businessKey");
        String result = text(payload, "result");
        if (eventId == null || eventId.length() > 128 || itemId == null || itemId.length() > 36
                || businessKey == null || businessKey.isBlank() || businessKey.length() > 128) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "回调须包含有效的事件标识、发布项标识和发送业务键");
        }
        if (result == null || !Set.of("SUCCEEDED", "FAILED", "UNKNOWN").contains(result)) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "回调结果取值不受支持");
        }
        String publishedAt = text(payload, "publishedAt");
        if (publishedAt != null) {
            try {
                Instant.parse(publishedAt);
            } catch (DateTimeParseException ex) {
                throw new BusinessException(ErrorCode.VALIDATION_FAILED, "实际发布时间格式无效");
            }
        }
        String tenantId = channels.tenantIdOfItem(itemId, channel)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, "发布项不存在"));

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("eventId", eventId);
        try {
            events.insertEvent(java.util.UUID.randomUUID().toString(), eventId, tenantId, itemId, channel, raw,
                    Instant.now());
            response.put("duplicate", false);
        } catch (DuplicateKeyException ex) {
            response.put("duplicate", true);
        }
        return response;
    }

    private void verifySignature(String raw, String signature) {
        if (webhookSecret == null || webhookSecret.isBlank()) {
            throw new BusinessException(ErrorCode.UNAUTHENTICATED, "渠道回调尚未启用");
        }
        if (signature == null || signature.isBlank()) {
            throw new BusinessException(ErrorCode.UNAUTHENTICATED, "回调缺少签名");
        }
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            String expected = HexFormat.of().formatHex(digest.digest(
                    (webhookSecret + raw).getBytes(StandardCharsets.UTF_8)));
            if (!constantTimeEquals(expected, signature)) {
                throw new BusinessException(ErrorCode.UNAUTHENTICATED, "回调签名不匹配");
            }
        } catch (BusinessException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "回调验签失败");
        }
    }

    private static boolean constantTimeEquals(String a, String b) {
        if (a.length() != b.length()) {
            return false;
        }
        int result = 0;
        for (int i = 0; i < a.length(); i++) {
            result |= a.charAt(i) ^ b.charAt(i);
        }
        return result == 0;
    }

    private JsonNode parse(String raw) {
        try {
            return objectMapper.readTree(raw);
        } catch (Exception ex) {
            throw new BusinessException(ErrorCode.MALFORMED_REQUEST, "回调报文无法解析");
        }
    }

    private static String text(JsonNode node, String field) {
        return node.hasNonNull(field) ? node.get(field).asText() : null;
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value.trim();
            }
        }
        return null;
    }
}
