package cn.itence.geo.content;

import java.util.ArrayList;
import java.util.List;

import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import cn.itence.geo.creation.KnowledgeRepository;
import cn.itence.geo.creation.KnowledgeVersion;

/**
 * 审核辅助：按企业知识库与稿件内容给出提示，只做提示，不替代人工审核。
 * 覆盖品牌用名、城市主题一致性、绝对化用语与证书案例来源。
 */
@Component
public class ContentReviewAssistant {

    private static final List<String> ABSOLUTE_TERMS = List.of(
            "最", "第一", "顶级", "全网", "唯一", "100%", "国家级", "世界级", "独家", "绝对");

    private final ContentRepository contents;
    private final KnowledgeRepository knowledge;
    private final ObjectMapper objectMapper;

    public ContentReviewAssistant(ContentRepository contents, KnowledgeRepository knowledge,
                                  ObjectMapper objectMapper) {
        this.contents = contents;
        this.knowledge = knowledge;
        this.objectMapper = objectMapper;
    }

    public record Hint(String code, String level, String message, String field) {
    }

    public List<Hint> hints(String tenantId, String projectId, String draftId) {
        var draft = contents.findDraft(draftId)
                .filter(d -> tenantId.equals(d.tenantId()) && projectId.equals(d.projectId()))
                .orElse(null);
        if (draft == null) {
            return List.of();
        }
        var revision = contents.findRevision(draft.id(), draft.currentRevision()).orElse(null);
        if (revision == null) {
            return List.of();
        }
        String title = revision.title() == null ? "" : revision.title();
        String description = revision.description() == null ? "" : revision.description();
        String topics = String.join(" ", readList(revision.topicsJson()));
        String body = title + " " + description + " " + topics;

        List<Hint> hints = new ArrayList<>();
        var snapshot = defaultKnowledge(tenantId, projectId);
        if (snapshot != null) {
            checkBrand(snapshot, body, hints);
            checkCity(revision.promotionArea(), body, hints);
            checkSources(snapshot, body, hints);
        }
        checkAbsolute(body, hints);
        return hints;
    }

    private void checkBrand(JsonNode snapshot, String body, List<Hint> hints) {
        String full = text(snapshot, "fullName");
        String shortName = text(snapshot, "shortName");
        boolean fullPresent = full != null && body.contains(full);
        boolean shortPresent = shortName != null && body.contains(shortName);
        if (!fullPresent && !shortPresent) {
            String used = full != null ? full : shortName;
            hints.add(new Hint("BRAND_NAME_MISSING", "warning",
                    "稿件未出现企业全称或品牌简称「" + used + "」，请核对品牌用名", "title"));
        }
    }

    private void checkCity(String promotionArea, String body, List<Hint> hints) {
        if (promotionArea == null || promotionArea.isBlank()) {
            return;
        }
        if (!body.contains(promotionArea)) {
            hints.add(new Hint("CITY_TOPIC_MISMATCH", "info",
                    "推广区域「" + promotionArea + "」未在标题、话题或描述中出现，请确认主题一致", "promotionArea"));
        }
    }

    private void checkSources(JsonNode snapshot, String body, List<Hint> hints) {
        boolean mentionsClaim = body.contains("证书") || body.contains("资质") || body.contains("认证")
                || body.contains("案例") || body.contains("获奖") || body.contains("荣誉");
        if (mentionsClaim) {
            String qualifications = text(snapshot, "qualifications");
            String cases = text(snapshot, "cases");
            String sources = text(snapshot, "sources");
            if ((qualifications == null || qualifications.isBlank())
                    && (cases == null || cases.isBlank())
                    && (sources == null || sources.isBlank())) {
                hints.add(new Hint("CLAIM_SOURCE_MISSING", "warning",
                        "稿件提到证书、资质或案例，但知识库未填写对应内容与来源", "description"));
            }
        }
    }

    private void checkAbsolute(String body, List<Hint> hints) {
        for (String term : ABSOLUTE_TERMS) {
            if (body.contains(term)) {
                hints.add(new Hint("ABSOLUTE_TERM", "warning",
                        "检测到绝对化用语「" + term + "」，企业宣传需避免虚假宣传与绝对化表述", "description"));
                break;
            }
        }
    }

    private JsonNode defaultKnowledge(String tenantId, String projectId) {
        return knowledge.listBases(tenantId, projectId, null).stream()
                .filter(base -> base.isDefault())
                .findFirst()
                .flatMap(base -> knowledge.findVersion(base.id(), base.currentVersion()))
                .map(this::readSnapshot)
                .orElse(null);
    }

    private JsonNode readSnapshot(KnowledgeVersion version) {
        try {
            return objectMapper.readTree(version.snapshotJson());
        } catch (Exception ex) {
            return null;
        }
    }

    private static String text(JsonNode node, String field) {
        if (node == null || !node.hasNonNull(field)) {
            return null;
        }
        String value = node.get(field).asText();
        return value == null || value.isBlank() ? null : value;
    }

    private List<String> readList(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(json, new com.fasterxml.jackson.core.type.TypeReference<List<String>>() {
            });
        } catch (Exception ex) {
            return List.of();
        }
    }
}
