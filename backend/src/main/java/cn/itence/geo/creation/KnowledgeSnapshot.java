package cn.itence.geo.creation;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * 知识库版本快照：企业全称、简称、主营、优势、案例与资质、补充资料与来源。
 * 快照不可变，创作任务引用具体版本（设计文档 §6 knowledge_version）。
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record KnowledgeSnapshot(
        String fullName,
        String shortName,
        String business,
        String advantages,
        String cases,
        String qualifications,
        String extra,
        String sources) {
}
