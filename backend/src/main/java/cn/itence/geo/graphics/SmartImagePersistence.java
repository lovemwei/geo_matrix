package cn.itence.geo.graphics;

import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import cn.itence.geo.common.audit.AuditRecorder;
import cn.itence.geo.creation.GrainProperties;
import cn.itence.geo.creation.GrainService;
import cn.itence.geo.creation.TextResource;
import cn.itence.geo.creation.TextResourceRepository;

/**
 * 智能制图的事务边界：短文入库、按张结算与状态推进。
 * 账务按尝试记账：本次尝试预期生成 pre 条、实际入库 added 条，added 结算、其余退回；
 * 重复完成同一尝试不会重复扣费。
 */
@Component
public class SmartImagePersistence {

    private final SmartImageTaskRepository tasks;
    private final TextResourceRepository texts;
    private final GrainService grain;
    private final GrainProperties prices;
    private final AuditRecorder audit;

    public SmartImagePersistence(SmartImageTaskRepository tasks, TextResourceRepository texts, GrainService grain,
                                 GrainProperties prices, AuditRecorder audit) {
        this.tasks = tasks;
        this.texts = texts;
        this.grain = grain;
        this.prices = prices;
        this.audit = audit;
    }

    @Transactional
    public void saveDescriptions(List<TextResource> rows) {
        for (TextResource row : rows) {
            texts.insert(row);
        }
    }

    @Transactional
    public void finish(SmartImageTask task, int preCount, int addedTexts, int images, int attempt) {
        settleAttempt(task, preCount, addedTexts, attempt);
        boolean complete = images >= task.titles().size();
        String status = complete ? "SUCCEEDED" : (images > 0 ? "PARTIAL" : "FAILED");
        String error = complete ? null : "已出图 " + images + "/" + task.titles().size() + " 张";
        long settled = task.settledGrain() + (long) addedTexts * prices.priceOf("DESCRIPTION");
        tasks.complete(task.id(), status, images, settled, error);
        audit.record(new AuditRecorder.AuditEntry(task.tenantId(), task.createdBy(), "image.smart.finished",
                "smart_image_task", task.id(), null, Map.of("images", images, "texts", addedTexts,
                        "attempt", attempt, "settled", settled)));
    }

    @Transactional
    public void fail(SmartImageTask task, int preCount, int addedTexts, int attempt, String message) {
        settleAttempt(task, preCount, addedTexts, attempt);
        String error = message == null || message.isBlank() ? "未知错误" : message;
        long settled = task.settledGrain() + (long) addedTexts * prices.priceOf("DESCRIPTION");
        tasks.complete(task.id(), "FAILED", 0, settled, error);
        audit.record(new AuditRecorder.AuditEntry(task.tenantId(), task.createdBy(), "image.smart.failed",
                "smart_image_task", task.id(), null, Map.of("attempt", attempt, "error", error)));
    }

    private void settleAttempt(SmartImageTask task, int preCount, int addedTexts, int attempt) {
        long unit = prices.priceOf("DESCRIPTION");
        String key = "sit:" + task.id();
        grain.settle(task.tenantId(), key + ":settle:" + attempt, (long) addedTexts * unit,
                "smart_image_task", task.id());
        grain.release(task.tenantId(), key + ":release:" + attempt, (long) (preCount - addedTexts) * unit,
                "smart_image_task", task.id());
    }
}
