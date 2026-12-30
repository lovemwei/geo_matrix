package cn.itence.geo.graphics;

import java.io.ByteArrayInputStream;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import cn.itence.geo.common.audit.AuditRecorder;
import cn.itence.geo.common.auth.AuthenticatedOperator;
import cn.itence.geo.common.error.BusinessException;
import cn.itence.geo.common.error.ErrorCode;
import cn.itence.geo.media.MediaAsset;
import cn.itence.geo.media.MediaGroup;
import cn.itence.geo.media.MediaRepository;
import cn.itence.geo.media.MediaService;
import cn.itence.geo.media.MediaStorage;
import cn.itence.geo.media.MediaValidation;
import cn.itence.geo.project.ClientProject;
import cn.itence.geo.project.ProjectAccessGuard;

/**
 * 模板制图（设计文档 §4、§7、R08）：保存版本化布局，按布局把文本渲染成 PNG 进入素材库。
 * 渲染是本机合成、不调用模型，因此不计算粒；字体用 JDK 逻辑字体，不内嵌商用字体。
 */
@Component
public class ImageTemplateService {

    private static final int MAX_BATCH_TITLES = 20;
    private static final int MAX_COUNT = 10;
    /** 单次渲染的像素总量上限：20 张 1080×1080 约 2300 万，2048² 的大图只能少量出。 */
    private static final long MAX_RENDER_PIXELS = 24_000_000L;
    private static final int MAX_TITLE = 120;
    private static final int MAX_DESCRIPTION = 600;
    private static final int MAX_BRAND = 60;

    private final ImageTemplateRepository templates;
    private final ProjectAccessGuard guard;
    private final AuditRecorder audit;
    private final TemplateRenderer renderer;
    private final MediaStorage storage;
    private final MediaRepository media;
    private final MediaService mediaService;
    private final ObjectMapper objectMapper;
    /** 同时只跑 2 个渲染请求，避免并发大图把 CPU 与堆占满。 */
    private final Semaphore renderSlots = new Semaphore(2);

    public ImageTemplateService(ImageTemplateRepository templates, ProjectAccessGuard guard, AuditRecorder audit,
                                TemplateRenderer renderer, MediaStorage storage, MediaRepository media,
                                MediaService mediaService, ObjectMapper objectMapper) {
        this.templates = templates;
        this.guard = guard;
        this.audit = audit;
        this.renderer = renderer;
        this.storage = storage;
        this.media = media;
        this.mediaService = mediaService;
        this.objectMapper = objectMapper;
    }

    public record TemplateResponse(String id, String projectId, String name, int width, int height, String status,
                                   int revision, TemplateLayout.Layout layout, Instant createdAt,
                                   Instant updatedAt) {
    }

    public record VersionResponse(int revision, TemplateLayout.Layout layout, Instant createdAt) {
    }

    public record CreateCommand(String projectId, String name, Integer width, Integer height, JsonNode layout) {
    }

    public record UpdateCommand(String name, JsonNode layout, Boolean archive) {
    }

    public record RenderCommand(String title, String description, String brand, List<String> titles,
                                Integer count, String groupId) {
    }

    @Transactional
    public TemplateResponse create(AuthenticatedOperator operator, CreateCommand command) {
        ClientProject project = guard.requirePlanEditor(operator, command.projectId());
        String name = requireName(command.name());
        int width = requireSize(command.width(), "画布宽度");
        int height = requireSize(command.height(), "画布高度");
        TemplateLayout.Layout layout = command.layout() == null
                ? TemplateLayout.defaults() : TemplateLayout.parse(command.layout());
        Instant now = Instant.now();
        ImageTemplate template = new ImageTemplate(UUID.randomUUID().toString(), operator.tenantId(), project.id(),
                name, width, height, "ACTIVE", 1, operator.memberId(), now, now);
        try {
            templates.insert(template);
        } catch (DuplicateKeyException duplicate) {
            throw new BusinessException(ErrorCode.CONFLICT, "同项目下已存在同名模板");
        }
        templates.insertVersion(new ImageTemplateVersion(UUID.randomUUID().toString(), template.id(), 1,
                json(layout), operator.memberId(), now));
        audit.record(new AuditRecorder.AuditEntry(operator.tenantId(), operator.memberId(),
                "image.template.created", "image_template", template.id(), null,
                Map.of("name", name, "size", width + "x" + height)));
        return response(template, layout);
    }

    @Transactional
    public TemplateResponse update(AuthenticatedOperator operator, String templateId, UpdateCommand command) {
        ImageTemplate template = requireTemplateForWrite(operator, templateId);
        ImageTemplate locked = templates.lock(template.id())
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null));
        String name = command.name() == null || command.name().isBlank()
                ? locked.name() : requireName(command.name());
        // 只有显式传 archive 才改状态：改名或改布局不应把已归档模板悄悄恢复为可用
        String status = command.archive() == null ? locked.status()
                : (command.archive() ? "ARCHIVED" : "ACTIVE");
        int revision = locked.revision();
        TemplateLayout.Layout layout = layoutOf(locked);
        if (command.layout() != null) {
            layout = TemplateLayout.parse(command.layout());
            revision++;
            templates.insertVersion(new ImageTemplateVersion(UUID.randomUUID().toString(), locked.id(), revision,
                    json(layout), operator.memberId(), Instant.now()));
        }
        try {
            templates.update(locked.id(), name, status, revision, Instant.now());
        } catch (DuplicateKeyException duplicate) {
            throw new BusinessException(ErrorCode.CONFLICT, "同项目下已存在同名模板");
        }
        audit.record(new AuditRecorder.AuditEntry(operator.tenantId(), operator.memberId(),
                "image.template.updated", "image_template", locked.id(), null,
                Map.of("revision", revision, "status", status)));
        ImageTemplate saved = templates.find(locked.id()).orElse(locked);
        return response(saved, layout);
    }

    public List<TemplateResponse> list(AuthenticatedOperator operator, String projectId, String status) {
        ClientProject project = guard.requireViewable(operator, projectId);
        String normalized = status == null || status.isBlank() ? null : status.trim().toUpperCase(Locale.ROOT);
        if (normalized != null && !List.of("ACTIVE", "ARCHIVED").contains(normalized)) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "状态取值不受支持: " + status);
        }
        return templates.list(operator.tenantId(), project.id(), normalized).stream()
                .map(template -> response(template, layoutOf(template))).toList();
    }

    public TemplateResponse get(AuthenticatedOperator operator, String templateId) {
        ImageTemplate template = requireTemplateVisible(operator, templateId);
        return response(template, layoutOf(template));
    }

    public List<VersionResponse> versions(AuthenticatedOperator operator, String templateId) {
        ImageTemplate template = requireTemplateVisible(operator, templateId);
        return templates.versions(template.id()).stream()
                .map(version -> new VersionResponse(version.revision(), parseLayout(version.layoutJson()),
                        version.createdAt()))
                .toList();
    }

    /**
     * 渲染到素材库：titles 给定时每个标题一张（最多 20），否则按 count 生成同文案的多个成品（1～10）。
     * 渲染与上传在事务外执行，入库记录与派生排队逐张完成。
     */
    public List<MediaService.AssetResponse> render(AuthenticatedOperator operator, String templateId,
                                                   RenderCommand command) {
        ImageTemplate template = requireTemplateForWrite(operator, templateId);
        if ("ARCHIVED".equals(template.status())) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "模板已归档，无法渲染");
        }
        TemplateLayout.Layout layout = layoutOf(template);
        String groupId = resolveGroup(operator, template, command.groupId());
        List<String> titles = resolveTitles(command);
        // 描述与品牌名可留空：没配置对应槽位的模板只渲染标题
        String description = optional(command.description(), MAX_DESCRIPTION, "描述");
        String brand = optional(command.brand(), MAX_BRAND, "品牌名");
        long pixels = (long) template.width() * template.height() * titles.size();
        if (pixels > MAX_RENDER_PIXELS) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED,
                    "单次渲染像素总量需不超过 " + (MAX_RENDER_PIXELS / 10000) + " 万，请减少张数或画布尺寸");
        }
        if (!acquireRenderSlot()) {
            throw new BusinessException(ErrorCode.CONFLICT, "渲染任务较多，请稍后重试");
        }
        try {
            List<MediaService.AssetResponse> assets = new ArrayList<>();
            for (int index = 0; index < titles.size(); index++) {
                Map<String, String> texts = new LinkedHashMap<>();
                texts.put("TITLE", titles.get(index));
                texts.put("DESCRIPTION", description);
                texts.put("BRAND", brand);
                TemplateRenderer.Rendered rendered = renderer.render(layout, template.width(), template.height(),
                        texts);
                assets.add(store(operator.tenantId(), template.projectId(), template, groupId, rendered,
                        operator.memberId(), index + 1, null, 0));
            }
            audit.record(new AuditRecorder.AuditEntry(operator.tenantId(), operator.memberId(),
                    "image.template.rendered", "image_template", template.id(), null,
                    Map.of("count", assets.size(), "revision", template.revision())));
            return assets;
        } finally {
            renderSlots.release();
        }
    }

    private boolean acquireRenderSlot() {
        try {
            return renderSlots.tryAcquire(5, TimeUnit.SECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "渲染被中断");
        }
    }

    /**
     * 智能制图内部渲染：Worker 没有登录身份，按任务冻结的租户、项目与模板渲染。
     * 产物记录来源任务号与序号，重跑时按序号补齐，不会重复入库。
     */
    public record TaskRenderItem(int number, String title, String description) {
    }

    public List<MediaService.AssetResponse> renderForTask(String tenantId, String projectId, String templateId,
                                                          List<TaskRenderItem> items, String groupId, String brand,
                                                          String createdBy, String taskId) {
        ImageTemplate template = templates.find(templateId)
                .filter(row -> tenantId.equals(row.tenantId()) && projectId.equals(row.projectId()))
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, "渲染模板不存在或不可访问"));
        if (!"ACTIVE".equals(template.status())) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "模板已归档，无法渲染");
        }
        TemplateLayout.Layout layout = layoutOf(template);
        List<MediaService.AssetResponse> assets = new ArrayList<>();
        for (TaskRenderItem item : items) {
            Map<String, String> texts = new LinkedHashMap<>();
            texts.put("TITLE", item.title());
            texts.put("DESCRIPTION", item.description());
            texts.put("BRAND", brand == null ? "" : brand);
            TemplateRenderer.Rendered rendered = renderer.render(layout, template.width(), template.height(), texts);
            assets.add(store(tenantId, projectId, template, groupId, rendered, createdBy, item.number(), taskId,
                    item.number()));
        }
        return assets;
    }

    private MediaService.AssetResponse store(String tenantId, String projectId, ImageTemplate template, String groupId,
                                             TemplateRenderer.Rendered rendered, String createdBy, int index,
                                             String jobId, int outputNo) {
        String assetId = UUID.randomUUID().toString();
        String fileName = "template-" + template.id().substring(0, 8) + "-" + index + ".png";
        String objectKey = MediaValidation.objectKey(projectId, assetId, fileName);
        storage.put(objectKey, rendered.contentType(), rendered.bytes().length,
                new ByteArrayInputStream(rendered.bytes()));
        Instant now = Instant.now();
        String checksum = sha256(rendered.bytes());
        media.insertGeneratedAsset(assetId, tenantId, projectId, groupId, "TEMPLATE", fileName, objectKey,
                rendered.contentType(), rendered.bytes().length, rendered.width(), rendered.height(), checksum,
                createdBy, now, jobId, outputNo);
        MediaAsset asset = media.findAsset(assetId)
                .orElseThrow(() -> new BusinessException(ErrorCode.INTERNAL_ERROR, null));
        mediaService.queueDerivation(asset, createdBy, "DERIVE");
        return MediaService.AssetResponse.of(asset);
    }

    private String resolveGroup(AuthenticatedOperator operator, ImageTemplate template, String groupId) {
        if (groupId == null || groupId.isBlank()) {
            return null;
        }
        MediaGroup group = media.findGroup(groupId.trim())
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null));
        if (!group.tenantId().equals(operator.tenantId()) || !group.projectId().equals(template.projectId())) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "分组不属于该模板所在项目");
        }
        return group.id();
    }

    private List<String> resolveTitles(RenderCommand command) {
        List<String> titles = new ArrayList<>();
        if (command.titles() != null && !command.titles().isEmpty()) {
            if (command.titles().size() > MAX_BATCH_TITLES) {
                throw new BusinessException(ErrorCode.VALIDATION_FAILED,
                        "单次最多渲染 " + MAX_BATCH_TITLES + " 个标题");
            }
            for (String title : command.titles()) {
                titles.add(clamp(title, MAX_TITLE, "标题"));
            }
            return titles;
        }
        String title = clamp(command.title(), MAX_TITLE, "标题");
        int count = command.count() == null ? 1 : command.count();
        if (count < 1 || count > MAX_COUNT) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "单次生成数量需在 1～" + MAX_COUNT + " 之间");
        }
        for (int index = 0; index < count; index++) {
            titles.add(title);
        }
        return titles;
    }

    private String clamp(String value, int max, String label) {
        String trimmed = value == null ? "" : value.trim();
        if (trimmed.isEmpty()) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, label + "不能为空");
        }
        if (trimmed.length() > max) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, label + "最长 " + max + " 个字符");
        }
        return trimmed;
    }

    /** 可选文本：允许留空，只校验长度。 */
    private String optional(String value, int max, String label) {
        String trimmed = value == null ? "" : value.trim();
        if (trimmed.length() > max) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, label + "最长 " + max + " 个字符");
        }
        return trimmed;
    }

    private String requireName(String name) {
        String trimmed = name == null ? "" : name.trim();
        if (trimmed.isEmpty() || trimmed.length() > 64) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "模板名称需为 1～64 个字符");
        }
        return trimmed;
    }

    private int requireSize(Integer value, String label) {
        int size = value == null ? 1080 : value;
        if (size < 200 || size > 2048) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, label + "需在 200～2048 像素之间");
        }
        return size;
    }

    private TemplateResponse response(ImageTemplate template, TemplateLayout.Layout layout) {
        return new TemplateResponse(template.id(), template.projectId(), template.name(), template.width(),
                template.height(), template.status(), template.revision(), layout, template.createdAt(),
                template.updatedAt());
    }

    private TemplateLayout.Layout layoutOf(ImageTemplate template) {
        return templates.findVersion(template.id(), template.revision())
                .map(version -> parseLayout(version.layoutJson()))
                .orElseThrow(() -> new BusinessException(ErrorCode.INTERNAL_ERROR, "模板布局版本缺失"));
    }

    private TemplateLayout.Layout parseLayout(String json) {
        try {
            return TemplateLayout.fromJson(objectMapper.readTree(json));
        } catch (BusinessException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "模板布局解析失败");
        }
    }

    private String json(TemplateLayout.Layout layout) {
        try {
            return objectMapper.writeValueAsString(TemplateLayout.toJson(layout));
        } catch (Exception ex) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "模板布局序列化失败");
        }
    }

    private String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (Exception ex) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "摘要计算失败");
        }
    }

    private ImageTemplate requireTemplateVisible(AuthenticatedOperator operator, String templateId) {
        ImageTemplate template = templates.find(templateId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null));
        if (!template.tenantId().equals(operator.tenantId())) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null);
        }
        guard.requireViewable(operator, template.projectId());
        return template;
    }

    private ImageTemplate requireTemplateForWrite(AuthenticatedOperator operator, String templateId) {
        ImageTemplate template = templates.find(templateId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null));
        if (!template.tenantId().equals(operator.tenantId())) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null);
        }
        guard.requirePlanEditor(operator, template.projectId());
        return template;
    }
}
