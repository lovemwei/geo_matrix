package cn.itence.geo.creation;

import cn.itence.geo.common.error.BusinessException;
import cn.itence.geo.common.error.ErrorCode;

/** 知识库字段归一与长度校验，超长或空名称统一按参数错误返回。 */
final class KnowledgeValidation {

    static final int NAME_MAX = 128;
    static final int FULL_NAME_MAX = 255;
    static final int SHORT_NAME_MAX = 128;
    static final int BUSINESS_MAX = 512;
    static final int TEXT_MAX = 8000;

    private KnowledgeValidation() {
    }

    static String name(String value) {
        return require(value, "知识库名称", NAME_MAX, true);
    }

    static KnowledgeSnapshot snapshot(KnowledgeSnapshot input) {
        if (input == null) {
            return new KnowledgeSnapshot(null, null, null, null, null, null, null, null);
        }
        return new KnowledgeSnapshot(
                require(input.fullName(), "企业全称", FULL_NAME_MAX, false),
                require(input.shortName(), "品牌简称", SHORT_NAME_MAX, false),
                require(input.business(), "主营业务", BUSINESS_MAX, false),
                require(input.advantages(), "企业优势", TEXT_MAX, false),
                require(input.cases(), "真实案例", TEXT_MAX, false),
                require(input.qualifications(), "资质与证书", TEXT_MAX, false),
                require(input.extra(), "补充资料", TEXT_MAX, false),
                require(input.sources(), "资料来源", TEXT_MAX, false));
    }

    /** 合并新旧快照：null 表示保留原值，空串表示清空。 */
    static KnowledgeSnapshot merge(KnowledgeSnapshot current, KnowledgeSnapshot patch) {
        if (patch == null) {
            return current;
        }
        return new KnowledgeSnapshot(
                pick(current.fullName(), patch.fullName()),
                pick(current.shortName(), patch.shortName()),
                pick(current.business(), patch.business()),
                pick(current.advantages(), patch.advantages()),
                pick(current.cases(), patch.cases()),
                pick(current.qualifications(), patch.qualifications()),
                pick(current.extra(), patch.extra()),
                pick(current.sources(), patch.sources()));
    }

    static String status(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String normalized = value.trim().toUpperCase();
        if (!"ACTIVE".equals(normalized) && !"ARCHIVED".equals(normalized)) {
            throw invalid("知识库状态取值不受支持: " + value);
        }
        return normalized;
    }

    private static String pick(String current, String patch) {
        return patch == null ? current : blankToNull(patch);
    }

    private static String require(String value, String field, int max, boolean required) {
        if (value == null || value.isBlank()) {
            if (required) {
                throw invalid(field + "不能为空");
            }
            return null;
        }
        String trimmed = value.trim();
        if (trimmed.length() > max) {
            throw invalid(field + "最长 " + max + " 个字符");
        }
        return trimmed;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static BusinessException invalid(String message) {
        return new BusinessException(ErrorCode.VALIDATION_FAILED, message);
    }
}
