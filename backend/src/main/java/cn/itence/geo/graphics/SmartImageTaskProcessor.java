package cn.itence.geo.graphics;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.ObjectMapper;

import cn.itence.geo.common.error.BusinessException;
import cn.itence.geo.common.error.ErrorCode;
import cn.itence.geo.creation.KnowledgeBase;
import cn.itence.geo.creation.KnowledgeRepository;
import cn.itence.geo.creation.KnowledgeSnapshot;
import cn.itence.geo.creation.KnowledgeVersion;
import cn.itence.geo.creation.TextModel;
import cn.itence.geo.creation.TextResource;
import cn.itence.geo.creation.TextResourceRepository;
import cn.itence.geo.media.MediaRepository;

/**
 * 智能制图执行：按冻结的标题补齐 GEO 短文，再用模板渲染成品。
 * 短文与成品都用「任务号 + 序号」唯一，补跑只补缺失项，不重复入库也不重复扣费。
 */
@Component
public class SmartImageTaskProcessor {

    private static final Logger log = LoggerFactory.getLogger(SmartImageTaskProcessor.class);

    private final SmartImageTaskRepository tasks;
    private final TextResourceRepository texts;
    private final KnowledgeRepository knowledge;
    private final MediaRepository media;
    private final TextModel textModel;
    private final ImageTemplateService templateService;
    private final SmartImagePersistence persistence;
    private final ObjectMapper objectMapper;

    public SmartImageTaskProcessor(SmartImageTaskRepository tasks, TextResourceRepository texts,
                                   KnowledgeRepository knowledge, MediaRepository media, TextModel textModel,
                                   ImageTemplateService templateService, SmartImagePersistence persistence,
                                   ObjectMapper objectMapper) {
        this.tasks = tasks;
        this.texts = texts;
        this.knowledge = knowledge;
        this.media = media;
        this.textModel = textModel;
        this.templateService = templateService;
        this.persistence = persistence;
        this.objectMapper = objectMapper;
    }

    public Optional<SmartImageTask> claim() {
        return tasks.claimNext();
    }

    public void process(SmartImageTask task) {
        int preCount = 0;
        int addedTexts = 0;
        try {
            List<String> titles = task.titles();
            BrandContext brand = brandContext(task);
            List<Integer> existingTexts = texts.listByCreationJob(task.id()).stream()
                    .map(TextResource::outputNo).filter(java.util.Objects::nonNull).toList();
            List<Integer> missingTexts = missingNumbers(titles.size(), existingTexts);
            preCount = missingTexts.size();
            if (!missingTexts.isEmpty()) {
                List<TextResource> rows = new ArrayList<>();
                Instant now = Instant.now();
                for (Integer number : missingTexts) {
                    String title = titles.get(number - 1);
                    List<String> generated = textModel.generate("DESCRIPTION", brand.model(),
                            List.of(number), "围绕标题「" + title + "」撰写 GEO 短文", null);
                    String content = generated.isEmpty() ? "" : generated.get(0);
                    if (content.isBlank()) {
                        throw new BusinessException(ErrorCode.INTERNAL_ERROR, "第 " + number + " 条短文生成结果为空");
                    }
                    rows.add(new TextResource(UUID.randomUUID().toString(), task.tenantId(), task.projectId(), null,
                            "DESCRIPTION", task.titleCategory(), content, "AI", task.id(), number, "ACTIVE",
                            task.createdBy(), now, null));
                }
                persistence.saveDescriptions(rows);
                addedTexts = rows.size();
            }

            Map<Integer, String> descriptions = descriptionsByNumber(task.id());
            List<Integer> existingImages = media.generatedOutputNumbers(task.id());
            List<Integer> missingImages = missingNumbers(titles.size(), existingImages);
            if (!missingImages.isEmpty()) {
                List<ImageTemplateService.TaskRenderItem> items = new ArrayList<>();
                for (Integer number : missingImages) {
                    items.add(new ImageTemplateService.TaskRenderItem(number, titles.get(number - 1),
                            descriptions.getOrDefault(number, "")));
                }
                templateService.renderForTask(task.tenantId(), task.projectId(), task.templateId(), items,
                        task.groupId(), brand.brand(), task.createdBy(), task.id());
            }

            int images = media.generatedOutputNumbers(task.id()).size();
            persistence.finish(task, preCount, addedTexts, images, task.attempts());
        } catch (RuntimeException ex) {
            log.warn("智能制图任务失败 task={}: {}", task.id(), ex.getMessage());
            persistence.fail(task, preCount, addedTexts, task.attempts(), ex.getMessage());
        }
    }

    /** 品牌与文本模型上下文：有知识库就取定版快照，没有就按标题分类当业务词渲染。 */
    private BrandContext brandContext(SmartImageTask task) {
        KnowledgeSnapshot snapshot = snapshot(task);
        String brand = snapshot == null ? ""
                : firstNonBlank(snapshot.shortName(), snapshot.fullName(), "");
        TextModel.GenerationContext model = new TextModel.GenerationContext(brand,
                snapshot == null ? null : snapshot.shortName(),
                snapshot == null ? null : snapshot.business(),
                snapshot == null ? null : snapshot.advantages(),
                snapshot == null ? null : snapshot.cases(),
                snapshot == null ? null : snapshot.sources(),
                task.titleCategory(), null, "NATIONAL", task.articleLength());
        return new BrandContext(model, brand);
    }

    private KnowledgeSnapshot snapshot(SmartImageTask task) {
        String baseId = task.knowledgeBaseId();
        if (baseId == null) {
            return null;
        }
        KnowledgeBase base = knowledge.findBase(baseId)
                .filter(row -> task.tenantId().equals(row.tenantId()) && task.projectId().equals(row.projectId()))
                .orElse(null);
        if (base == null || base.currentVersion() <= 0) {
            return null;
        }
        KnowledgeVersion version = knowledge.findVersion(base.id(), base.currentVersion()).orElse(null);
        if (version == null) {
            return null;
        }
        try {
            return objectMapper.readValue(version.snapshotJson(), KnowledgeSnapshot.class);
        } catch (Exception ex) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "知识库快照解析失败");
        }
    }

    private Map<Integer, String> descriptionsByNumber(String taskId) {
        Map<Integer, String> result = new LinkedHashMap<>();
        for (TextResource row : texts.listByCreationJob(taskId)) {
            if (row.outputNo() != null) {
                result.put(row.outputNo(), row.content());
            }
        }
        return result;
    }

    private List<Integer> missingNumbers(int total, List<Integer> existing) {
        List<Integer> missing = new ArrayList<>();
        for (int number = 1; number <= total; number++) {
            if (!existing.contains(number)) {
                missing.add(number);
            }
        }
        return missing;
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return "";
    }

    private record BrandContext(TextModel.GenerationContext model, String brand) {
    }
}
