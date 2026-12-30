package cn.itence.geo.creation;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import cn.itence.geo.common.audit.AuditRecorder;
import cn.itence.geo.media.MediaGroup;
import cn.itence.geo.media.MediaRepository;

/** 创作入库与账务的事务边界：入库、分项结算、退回与状态推进在同一事务内。 */
@Component
public class CreationPersistence {

    private final CreationRepository requests;
    private final TextResourceRepository texts;
    private final TextResourceService textResources;
    private final MediaRepository mediaRepository;
    private final GrainService grain;
    private final GrainProperties prices;
    private final AuditRecorder audit;

    public CreationPersistence(CreationRepository requests, TextResourceRepository texts,
                               TextResourceService textResources, MediaRepository mediaRepository,
                               GrainService grain, GrainProperties prices, AuditRecorder audit) {
        this.requests = requests;
        this.texts = texts;
        this.textResources = textResources;
        this.mediaRepository = mediaRepository;
        this.grain = grain;
        this.prices = prices;
        this.audit = audit;
    }

    public record RenderedImage(int number, String objectKey, String contentType, byte[] bytes,
                                int width, int height, String checksum) {
    }

    @Transactional
    public void saveText(CreationJob job, CreationRequest request, List<Integer> numbers, List<String> contents) {
        String groupId = textResources.ensureGroup(job.tenantId(), request.projectId(), job.type(),
                "AI-" + job.requestId().substring(0, 8));
        Instant now = Instant.now();
        for (int index = 0; index < numbers.size(); index++) {
            texts.insert(new TextResource(UUID.randomUUID().toString(), job.tenantId(), request.projectId(),
                    groupId, job.type(), null, contents.get(index), "AI", job.id(), numbers.get(index), "ACTIVE",
                    request.createdBy(), now, null));
        }
    }

    @Transactional
    public void saveImages(CreationJob job, CreationRequest request, List<RenderedImage> images) {
        String groupName = "AI-" + job.requestId().substring(0, 8);
        String groupId = mediaRepository.findGroupByName(request.projectId(), groupName)
                .map(MediaGroup::id)
                .orElseGet(() -> {
                    MediaGroup group = new MediaGroup(UUID.randomUUID().toString(), job.tenantId(),
                            request.projectId(), groupName, Instant.now());
                    mediaRepository.insertGroup(group);
                    return group.id();
                });
        Instant now = Instant.now();
        for (RenderedImage item : images) {
            mediaRepository.insertGenerated(UUID.randomUUID().toString(), job.tenantId(), request.projectId(),
                    groupId, "ai-" + job.requestId().substring(0, 8) + "-" + item.number() + ".png",
                    item.objectKey(), item.contentType(), item.bytes().length, item.width(), item.height(),
                    item.checksum(), request.createdBy(), now, job.id(), item.number());
        }
    }

    @Transactional
    public void finishJob(CreationJob job, int succeeded) {
        long unit = prices.priceOf(job.type());
        long settled = succeeded * unit;
        long unused = Math.max(0, (job.requestedCount() - succeeded) * unit);
        String key = "job:" + job.id() + ":attempt:" + job.attempts();
        grain.settle(job.tenantId(), key, settled, job.id());
        grain.release(job.tenantId(), key, unused, job.id());
        boolean complete = succeeded >= job.requestedCount();
        requests.completeJob(job.id(), succeeded, complete ? "SUCCEEDED" : "FAILED", settled,
                complete ? null : "仅生成 " + succeeded + "/" + job.requestedCount() + " 条");
        recompute(job.requestId());
        audit.record(new AuditRecorder.AuditEntry(job.tenantId(), job.requestId(), "creation.job.finished",
                "creation_job", job.id(), null, Map.of("type", job.type(), "succeeded", succeeded,
                        "requested", job.requestedCount(), "settled", settled)));
    }

    @Transactional
    public void failJob(CreationJob job, String message) {
        long unit = prices.priceOf(job.type());
        long unused = (long) job.requestedCount() * unit;
        grain.release(job.tenantId(), "job:" + job.id() + ":attempt:" + job.attempts(), unused, job.id());
        requests.completeJob(job.id(), 0, "FAILED", 0,
                message == null ? "未知错误" : (message.length() > 240 ? message.substring(0, 240) : message));
        recompute(job.requestId());
    }

    /** 每个子任务结束后重算请求状态：全部成功 / 部分成功 / 失败 / 仍在执行。 */
    private void recompute(String requestId) {
        List<String> statuses = requests.jobStatuses(requestId);
        boolean running = statuses.stream().anyMatch(status -> "PENDING".equals(status) || "RUNNING".equals(status));
        long succeeded = statuses.stream().filter("SUCCEEDED"::equals).count();
        String status = running ? "RUNNING"
                : succeeded == statuses.size() ? "SUCCEEDED"
                : succeeded == 0 ? "FAILED" : "PARTIAL";
        requests.updateRequest(requestId, status, requests.sumSettled(requestId));
    }
}
