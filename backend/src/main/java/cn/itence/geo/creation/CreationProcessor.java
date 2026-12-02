package cn.itence.geo.creation;

import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.ObjectMapper;

import cn.itence.geo.common.error.BusinessException;
import cn.itence.geo.common.error.ErrorCode;
import cn.itence.geo.media.MediaStorage;

/**
 * 子任务执行：按缺失序号生成，生成与对象上传在事务外，入库与账务交给 {@link CreationPersistence}。
 * 序号唯一保证补跑不重复入库，也不重复扣费。
 */
@Component
public class CreationProcessor {

    private static final Logger log = LoggerFactory.getLogger(CreationProcessor.class);
    private static final Pattern SLOT = Pattern.compile("\\{\\{\\s*([A-Za-z][A-Za-z0-9_]{0,31})\\s*\\}\\}");

    private final CreationRepository requests;
    private final TextResourceRepository texts;
    private final PromptRepository prompts;
    private final MediaRepositoryRef mediaRef;
    private final MediaStorage storage;
    private final TextModel textModel;
    private final ImageModel imageModel;
    private final CreationPersistence persistence;
    private final ObjectMapper objectMapper;

    public CreationProcessor(CreationRepository requests, TextResourceRepository texts, PromptRepository prompts,
                             MediaRepositoryRef mediaRef,
                             MediaStorage storage, TextModel textModel, ImageModel imageModel,
                             CreationPersistence persistence, ObjectMapper objectMapper) {
        this.requests = requests;
        this.texts = texts;
        this.prompts = prompts;
        this.mediaRef = mediaRef;
        this.storage = storage;
        this.textModel = textModel;
        this.imageModel = imageModel;
        this.persistence = persistence;
        this.objectMapper = objectMapper;
    }

    /** 媒体产出序号查询的薄封装，避免处理器直接依赖媒体仓储的其它能力。 */
    @Component
    public static class MediaRepositoryRef {
        private final cn.itence.geo.media.MediaRepository repository;

        public MediaRepositoryRef(cn.itence.geo.media.MediaRepository repository) {
            this.repository = repository;
        }

        List<Integer> outputNumbers(String jobId) {
            return repository.generatedOutputNumbers(jobId);
        }
    }

    /** 认领一个待处理子任务；没有待处理项时返回空。 */
    public java.util.Optional<CreationJob> claim() {
        return requests.claimNextJob();
    }

    public void process(CreationJob job) {
        try {
            CreationRequest request = requests.findRequest(job.requestId())
                    .orElseThrow(() -> new IllegalStateException("创作请求不存在: " + job.requestId()));
            KnowledgeSnapshot snapshot = snapshot(request);
            int succeeded = "IMAGE".equals(job.type())
                    ? processImages(job, request, snapshot)
                    : processText(job, request, snapshot);
            persistence.finishJob(job, succeeded);
        } catch (RuntimeException ex) {
            log.warn("创作子任务失败 job={} type={}: {}", job.id(), job.type(), ex.getMessage());
            persistence.failJob(job, ex.getMessage());
        }
    }

    private int processText(CreationJob job, CreationRequest request, KnowledgeSnapshot snapshot) {
        List<Integer> existing = texts.outputNumbers(job.id());
        List<Integer> missing = missingNumbers(job.requestedCount(), existing);
        if (missing.isEmpty()) {
            return existing.size();
        }
        Map<String, String> variables = promptVariables(request, snapshot, missing.size());
        List<String> generated = textModel.generate(job.type(), context(request, snapshot), missing,
                renderPrompt(request, job.type(), variables), renderPrompt(request, "CONTEXT", variables));
        List<String> validated = new ArrayList<>();
        for (String value : generated) {
            validated.add(TextResourceService.requireContent(job.type(), value));
        }
        persistence.saveText(job, request, missing, validated);
        return existing.size() + validated.size();
    }

    private int processImages(CreationJob job, CreationRequest request, KnowledgeSnapshot snapshot) {
        List<Integer> existing = mediaRef.outputNumbers(job.id());
        List<Integer> missing = missingNumbers(job.requestedCount(), existing);
        if (missing.isEmpty()) {
            return existing.size();
        }
        List<CreationPersistence.RenderedImage> saved = new ArrayList<>();
        Map<String, String> variables = promptVariables(request, snapshot, 1);
        String prompt = renderPrompt(request, "IMAGE", variables);
        String contextPrompt = renderPrompt(request, "CONTEXT", variables);
        for (Integer number : missing) {
            ImageModel.Rendered image = imageModel.render(request.imageSpec(), number, prompt, contextPrompt);
            String objectKey = "projects/" + request.projectId() + "/ai/" + job.id() + "/" + number + ".png";
            storage.put(objectKey, image.contentType(), image.bytes().length,
                    new java.io.ByteArrayInputStream(image.bytes()));
            saved.add(new CreationPersistence.RenderedImage(number, objectKey, image.contentType(),
                    image.bytes(), image.width(), image.height(), md5(image.bytes())));
        }
        persistence.saveImages(job, request, saved);
        return existing.size() + saved.size();
    }

    private Map<String, String> promptVariables(CreationRequest request, KnowledgeSnapshot snapshot, int count) {
        Map<String, String> variables = new HashMap<>();
        variables.put("brand", request.brandName());
        variables.put("fullName", snapshot.fullName());
        variables.put("shortName", snapshot.shortName());
        variables.put("business", snapshot.business() == null ? request.businessWords() : snapshot.business());
        variables.put("businessWords", request.businessWords());
        variables.put("city", request.city() == null || request.city().isBlank() ? "全国" : request.city());
        variables.put("regionMode", request.regionMode());
        variables.put("advantages", snapshot.advantages());
        variables.put("cases", snapshot.cases());
        variables.put("qualifications", snapshot.qualifications());
        variables.put("sources", snapshot.sources());
        variables.put("count", String.valueOf(count));
        variables.put("length", String.valueOf(request.descriptionLength()));
        return variables;
    }

    private String renderPrompt(CreationRequest request, String type, Map<String, String> variables) {
        CreationRequest.PromptRef ref = request.promptVersions().get(type);
        if (ref == null) {
            return null;
        }
        String body = prompts.findVersion(ref.templateId(), ref.version()).map(PromptVersion::body)
                .orElseThrow(() -> new BusinessException(ErrorCode.VALIDATION_FAILED, "创作引用的提示词版本不存在"));
        return SLOT.matcher(body).replaceAll(match -> {
            String key = match.group(1);
            return Matcher.quoteReplacement(variables.containsKey(key) ? java.util.Objects.toString(variables.get(key), "")
                    : match.group());
        });
    }

    private KnowledgeSnapshot snapshot(CreationRequest request) {
        String json = requests.knowledgeSnapshot(request.knowledgeBaseId(), request.knowledgeVersion());
        if (json == null) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "知识库版本不存在");
        }
        try {
            return objectMapper.readValue(json, KnowledgeSnapshot.class);
        } catch (Exception ex) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, null);
        }
    }

    private TextModel.GenerationContext context(CreationRequest request, KnowledgeSnapshot snapshot) {
        return new TextModel.GenerationContext(request.brandName(), snapshot.shortName(), snapshot.business(),
                snapshot.advantages(), snapshot.cases(), snapshot.sources(), request.businessWords(),
                request.city(), request.regionMode(), request.descriptionLength());
    }

    private List<Integer> missingNumbers(int requested, List<Integer> existing) {
        List<Integer> missing = new ArrayList<>();
        for (int number = 1; number <= requested; number++) {
            if (!existing.contains(number)) {
                missing.add(number);
            }
        }
        return missing;
    }

    private String md5(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(bytes));
        } catch (Exception ex) {
            return null;
        }
    }
}
