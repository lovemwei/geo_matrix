package cn.itence.geo.publishing;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * 计划的候选选择：账号组或具体账号、素材分组与配图数、去重策略。
 * 分组在预览时解析为实际 ID（S2），草稿只保存选择意图。
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record PlanSelection(
        String accountGroupId,
        List<String> accountIds,
        String mediaGroupId,
        String titleGroupId,
        String topicGroupId,
        String descriptionGroupId,
        Integer imagesPerPost,
        String mediaReuse,
        List<String> contentIds) {

    boolean usesResourceGroups() {
        return mediaGroupId != null || titleGroupId != null || topicGroupId != null || descriptionGroupId != null;
    }
}
