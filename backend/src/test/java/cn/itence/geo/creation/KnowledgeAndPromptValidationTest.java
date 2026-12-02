package cn.itence.geo.creation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.junit.jupiter.api.Test;

import cn.itence.geo.common.error.BusinessException;
import cn.itence.geo.common.error.ErrorCode;

/** 知识库与提示词的字段规则（纯函数，便于覆盖边界）。 */
class KnowledgeAndPromptValidationTest {

    @Test
    void knowledgeNameIsRequiredAndTrimmed() {
        assertThat(KnowledgeValidation.name("  主库  ")).isEqualTo("主库");
        assertThatThrownBy(() -> KnowledgeValidation.name("  "))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getErrorCode())
                .isEqualTo(ErrorCode.VALIDATION_FAILED);
    }

    @Test
    void knowledgeSnapshotTrimsAndCaps() {
        KnowledgeSnapshot snapshot = KnowledgeValidation.snapshot(new KnowledgeSnapshot(
                " 某某家政服务有限公司 ", " 某某家政 ", " 保洁 ", " 十年经验 ", " ", null, null, " 官网 "));
        assertThat(snapshot.fullName()).isEqualTo("某某家政服务有限公司");
        assertThat(snapshot.shortName()).isEqualTo("某某家政");
        assertThat(snapshot.cases()).isNull();
        assertThatThrownBy(() -> KnowledgeValidation.snapshot(new KnowledgeSnapshot(
                "x".repeat(300), null, null, null, null, null, null, null)))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    void knowledgeMergeKeepsUnsetFieldsAndAllowsClearing() {
        KnowledgeSnapshot current = new KnowledgeSnapshot("全称", "简称", "保洁", "优势", "案例", null, null, "来源");
        KnowledgeSnapshot patch = new KnowledgeSnapshot(null, "", null, "新优势", null, null, "补充", null);
        KnowledgeSnapshot merged = KnowledgeValidation.merge(current, patch);
        assertThat(merged.fullName()).isEqualTo("全称");
        assertThat(merged.shortName()).isNull();
        assertThat(merged.advantages()).isEqualTo("新优势");
        assertThat(merged.extra()).isEqualTo("补充");
        assertThat(merged.sources()).isEqualTo("来源");
    }

    @Test
    void promptTypesAndChannelsAreEnumerated() {
        assertThat(PromptValidation.type("title")).isEqualTo("TITLE");
        assertThat(PromptValidation.channel(null)).isEqualTo("ALL");
        assertThatThrownBy(() -> PromptValidation.type("SUMMARY")).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> PromptValidation.channel("WEIBO")).isInstanceOf(BusinessException.class);
    }

    @Test
    void promptBodyAndVariablesAreChecked() {
        assertThat(PromptValidation.body(" 内容 ")).isEqualTo("内容");
        assertThatThrownBy(() -> PromptValidation.body(" "))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("正文");
        assertThat(PromptValidation.variables(List.of("brand", "city", "brand"))).containsExactly("brand", "city");
        assertThatThrownBy(() -> PromptValidation.variables(List.of("1bad")))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("变量名");
    }
}
