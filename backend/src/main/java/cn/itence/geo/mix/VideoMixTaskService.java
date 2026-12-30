package cn.itence.geo.mix;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import cn.itence.geo.common.audit.AuditRecorder;
import cn.itence.geo.common.auth.AuthenticatedOperator;
import cn.itence.geo.common.error.BusinessException;
import cn.itence.geo.common.error.ErrorCode;
import cn.itence.geo.creation.GrainProperties;
import cn.itence.geo.creation.GrainService;
import cn.itence.geo.media.MediaAsset;
import cn.itence.geo.media.MediaGroup;
import cn.itence.geo.media.MediaRepository;
import cn.itence.geo.project.ClientProject;
import cn.itence.geo.project.ProjectAccessGuard;

/**
 * 快速成片（复刻方案「私信与视频混剪 · 快速成片」）：标题 + 多镜头直拼 + 可选字幕。
 * 提交时冻结素材与规格并按次预占算粒；合成走 {@link VideoComposer} 端口，接 FFmpeg 时只换实现。
 */
@Component
public class VideoMixTaskService {

    private static final int MAX_CLIPS = 10;
    private static final int MIN_DURATION = 3;
    private static final int MAX_DURATION = 60;
    private static final Pattern SPEC = Pattern.compile("^(\\d{3,4})x(\\d{3,4})$");

    private final VideoMixTaskRepository tasks;
    private final MediaRepository media;
    private final GrainService grain;
    private final GrainProperties prices;
    private final ProjectAccessGuard guard;
    private final AuditRecorder audit;

    public VideoMixTaskService(VideoMixTaskRepository tasks, MediaRepository media, GrainService grain,
                               GrainProperties prices, ProjectAccessGuard guard, AuditRecorder audit) {
        this.tasks = tasks;
        this.media = media;
        this.grain = grain;
        this.prices = prices;
        this.guard = guard;
        this.audit = audit;
    }

    public record CreateCommand(String projectId, String title, String script, Boolean subtitleEnabled,
                                Integer durationSeconds, String spec, List<String> clipAssetIds, String groupId) {
    }

    public record TaskResponse(String id, String projectId, String title, String script, boolean subtitleEnabled,
                               int durationSeconds, String spec, List<String> clipAssetIds, String outputGroupId,
                               String status, String outputAssetId, long estimatedGrain, long reservedGrain,
                               long settledGrain, String lastError, Instant createdAt, Instant updatedAt) {
    }

    @Transactional
    public TaskResponse create(AuthenticatedOperator operator, CreateCommand command) {
        ClientProject project = guard.requirePlanEditor(operator, command.projectId());
        String title = requireTitle(command.title());
        String script = optional(command.script(), 2000, "脚本");
        int duration = requireDuration(command.durationSeconds());
        String spec = requireSpec(command.spec());
        List<String> clips = resolveClips(operator, project, command.clipAssetIds());
        String groupId = resolveGroup(operator, project, command.groupId());
        long cost = prices.priceOf("MIX");
        String taskId = UUID.randomUUID().toString();
        Instant now = Instant.now();
        grain.reserve(operator.tenantId(), "mix:" + taskId + ":reserve", cost, "video_mix_task", taskId);
        VideoMixTask task = new VideoMixTask(taskId, operator.tenantId(), project.id(), title, script,
                Boolean.TRUE.equals(command.subtitleEnabled()), duration, spec, String.join(",", clips), groupId,
                "PENDING", null, cost, cost, 0, 0, now, null, null, operator.memberId(), now, now);
        tasks.insert(task);
        audit.record(new AuditRecorder.AuditEntry(operator.tenantId(), operator.memberId(), "video.mix.created",
                "video_mix_task", taskId, null, Map.of("clips", clips.size(), "duration", duration, "spec", spec,
                        "subtitle", task.subtitleEnabled())));
        return response(task);
    }

    public List<TaskResponse> list(AuthenticatedOperator operator, String projectId, Integer limit) {
        ClientProject project = guard.requireViewable(operator, projectId);
        int size = limit == null ? 20 : Math.min(Math.max(limit, 1), 100);
        return tasks.list(operator.tenantId(), project.id(), size).stream().map(VideoMixTaskService::response).toList();
    }

    public TaskResponse get(AuthenticatedOperator operator, String taskId) {
        return response(requireVisible(operator, taskId));
    }

    /** 补跑：只有失败的任务能重排，重新预占一次合成费用。 */
    @Transactional
    public TaskResponse retry(AuthenticatedOperator operator, String taskId) {
        VideoMixTask task = requireVisible(operator, taskId);
        guard.requirePlanEditor(operator, task.projectId());
        if ("RUNNING".equals(task.status())) {
            throw new BusinessException(ErrorCode.CONFLICT, "任务正在执行，请稍后再试");
        }
        if ("PENDING".equals(task.status())) {
            throw new BusinessException(ErrorCode.CONFLICT, "任务已在队列中，无需重复提交");
        }
        if ("SUCCEEDED".equals(task.status())) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "该任务已合成完成");
        }
        long cost = prices.priceOf("MIX");
        grain.reserve(task.tenantId(), "mix:" + task.id() + ":retry:" + (task.attempts() + 1), cost,
                "video_mix_task", task.id());
        tasks.requeue(task.id());
        audit.record(new AuditRecorder.AuditEntry(task.tenantId(), operator.memberId(), "video.mix.retried",
                "video_mix_task", task.id(), null, Map.of("reserved", cost)));
        return response(tasks.find(task.id()).orElse(task));
    }

    private VideoMixTask requireVisible(AuthenticatedOperator operator, String taskId) {
        VideoMixTask task = tasks.find(taskId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null));
        if (!task.tenantId().equals(operator.tenantId())) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null);
        }
        guard.requireViewable(operator, task.projectId());
        return task;
    }

    /** 素材必须是同项目的 READY 视频，1～10 段，去重保序。 */
    private List<String> resolveClips(AuthenticatedOperator operator, ClientProject project, List<String> ids) {
        List<String> cleaned = ids == null ? List.of() : ids.stream()
                .filter(id -> id != null && !id.isBlank())
                .map(String::trim)
                .distinct()
                .toList();
        if (cleaned.isEmpty()) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "请至少选择 1 段视频素材");
        }
        if (cleaned.size() > MAX_CLIPS) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "单次最多拼接 " + MAX_CLIPS + " 段素材");
        }
        List<String> resolved = new ArrayList<>();
        for (String id : cleaned) {
            MediaAsset asset = media.findAsset(id)
                    .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, "素材不存在或不可访问"));
            if (!asset.tenantId().equals(operator.tenantId()) || !project.id().equals(asset.projectId())) {
                throw new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, "素材不存在或不可访问");
            }
            if (!"READY".equals(asset.status())) {
                throw new BusinessException(ErrorCode.VALIDATION_FAILED, "素材尚未上传完成或已归档");
            }
            if (asset.contentType() == null || !asset.contentType().toLowerCase(Locale.ROOT).startsWith("video/")) {
                throw new BusinessException(ErrorCode.VALIDATION_FAILED, "快速成片只接受视频素材");
            }
            resolved.add(id);
        }
        return resolved;
    }

    private String resolveGroup(AuthenticatedOperator operator, ClientProject project, String groupId) {
        if (groupId == null || groupId.isBlank()) {
            return null;
        }
        MediaGroup group = media.findGroup(groupId.trim())
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null));
        if (!group.tenantId().equals(operator.tenantId()) || !group.projectId().equals(project.id())) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "分组不属于该项目");
        }
        return group.id();
    }

    private static String requireTitle(String value) {
        String trimmed = value == null ? "" : value.trim();
        if (trimmed.isEmpty() || trimmed.length() > 120) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "标题需为 1～120 个字符");
        }
        return trimmed;
    }

    private static String optional(String value, int max, String label) {
        String trimmed = value == null ? "" : value.trim();
        if (trimmed.length() > max) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, label + "最长 " + max + " 个字符");
        }
        return trimmed;
    }

    private static int requireDuration(Integer value) {
        int seconds = value == null ? 8 : value;
        if (seconds < MIN_DURATION || seconds > MAX_DURATION) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED,
                    "时长需在 " + MIN_DURATION + "～" + MAX_DURATION + " 秒之间");
        }
        return seconds;
    }

    /** 与合成器一致：边长 200～2048，取偶数满足编码器要求。 */
    private static String requireSpec(String value) {
        Matcher matcher = SPEC.matcher(value == null ? "" : value.trim().toLowerCase(Locale.ROOT));
        if (!matcher.matches()) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "视频规格格式应为 宽x高，例如 1080x1920");
        }
        int width = Integer.parseInt(matcher.group(1)) & ~1;
        int height = Integer.parseInt(matcher.group(2)) & ~1;
        if (width < 200 || height < 200 || width > 2048 || height > 2048) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "视频规格需在 200～2048 像素之间");
        }
        return width + "x" + height;
    }

    private static TaskResponse response(VideoMixTask task) {
        return new TaskResponse(task.id(), task.projectId(), task.title(), task.script(), task.subtitleEnabled(),
                task.durationSeconds(), task.spec(), task.clipAssetIdList(), task.outputGroupId(), task.status(),
                task.outputAssetId(), task.estimatedGrain(), task.reservedGrain(), task.settledGrain(),
                task.lastError(), task.createdAt(), task.updatedAt());
    }
}
