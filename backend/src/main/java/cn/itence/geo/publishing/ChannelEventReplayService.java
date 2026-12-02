package cn.itence.geo.publishing;

import java.time.Instant;
import java.util.List;

import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import cn.itence.geo.channel.ChannelEventRepository;
import cn.itence.geo.channel.ChannelEventRepository.EventRow;
import cn.itence.geo.common.error.BusinessException;
import cn.itence.geo.common.error.ErrorCode;

/**
 * 渠道事件重放：把未归并的回调按事件标识应用到发布项。
 * 重复与乱序回调只落一次，失败的事件保留待下一轮。
 */
@Component
public class ChannelEventReplayService {

    private final ChannelEventRepository events;
    private final PublishExecutionService execution;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate tx;

    public ChannelEventReplayService(ChannelEventRepository events, PublishExecutionService execution,
                                     ObjectMapper objectMapper, PlatformTransactionManager transactionManager) {
        this.events = events;
        this.execution = execution;
        this.objectMapper = objectMapper;
        this.tx = new TransactionTemplate(transactionManager);
        this.tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    /** 重放一批未处理事件，返回成功归并的数量。 */
    public int replay(String tenantId, int limit) {
        List<EventRow> pending = events.listUnprocessed(tenantId, limit);
        int replayed = 0;
        for (EventRow row : pending) {
            try {
                Boolean processed = tx.execute(status -> {
                    apply(row);
                    return events.markProcessed(row.id()) == 1;
                });
                if (Boolean.TRUE.equals(processed)) {
                    replayed++;
                }
            } catch (RuntimeException ex) {
                // 保留未处理状态，下轮重试，避免一次失败阻断整批
                continue;
            }
        }
        return replayed;
    }

    private void apply(EventRow row) {
        JsonNode payload = readPayload(row.payload());
        String businessKey = text(payload, "businessKey");
        String result = text(payload, "result");
        if (businessKey == null || result == null) {
            return;
        }
        String publishedAt = text(payload, "publishedAt");
        PublishGateway.DeliveryResult outcome = switch (result) {
            case "SUCCEEDED" -> new PublishGateway.DeliveryResult(PublishGateway.Outcome.DELIVERED,
                    text(payload, "externalId"), text(payload, "receiptUrl"), text(payload, "note"), null,
                    publishedAt == null ? null : Instant.parse(publishedAt));
            case "FAILED" -> PublishGateway.DeliveryResult.rejected(text(payload, "error"));
            case "UNKNOWN" -> PublishGateway.DeliveryResult.unknown(text(payload, "error"));
            default -> null;
        };
        if (outcome != null) {
            execution.applyCallback(row.tenantId(), row.itemId(), row.channel(), businessKey, row.eventId(), outcome);
        }
    }

    private JsonNode readPayload(String raw) {
        try {
            return objectMapper.readTree(raw);
        } catch (Exception ex) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "回调报文无法解析");
        }
    }

    private static String text(JsonNode node, String field) {
        return node.hasNonNull(field) ? node.get(field).asText() : null;
    }
}
