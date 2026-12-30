package cn.itence.geo.delivery;

import java.time.Instant;
import java.util.List;

/**
 * 自动回复规则：KEYWORD 按关键词命中，DEFAULT 兜底。
 * accountId 为空表示项目内全部账号；priority 数值小的先匹配。
 */
public record AutoReplyRule(String id, String tenantId, String projectId, String accountId, String matchType,
                            String keywords, String replyText, boolean enabled, int priority, String createdBy,
                            Instant createdAt, Instant updatedAt) {

    static final List<String> MATCH_TYPES = List.of("KEYWORD", "DEFAULT");

    /** 关键词列表：逗号分隔，忽略空白项。 */
    public List<String> keywordList() {
        if (keywords == null || keywords.isBlank()) {
            return List.of();
        }
        return java.util.Arrays.stream(keywords.split("[,，]"))
                .map(String::trim)
                .filter(item -> !item.isEmpty())
                .toList();
    }
}
