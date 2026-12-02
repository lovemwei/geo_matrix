package cn.itence.geo.content;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.junit.jupiter.api.Test;

import cn.itence.geo.common.error.BusinessException;
import cn.itence.geo.common.error.ErrorCode;

/** 稿件字段规则：标题、话题去重与 # 前缀、描述长度、退回必填理由。 */
class ContentValidationTest {

    @Test
    void topicsStripHashAndDedupe() {
        assertThat(ContentValidation.topics(List.of("#开荒保洁", "开荒保洁", " 成都家政 ", "")))
                .containsExactly("开荒保洁", "成都家政");
        assertThat(ContentValidation.topics(null)).isEmpty();
    }

    @Test
    void topicsAreBounded() {
        List<String> tooMany = java.util.stream.IntStream.range(0, 21).mapToObj(index -> "话题" + index).toList();
        assertThatThrownBy(() -> ContentValidation.topics(tooMany))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("最多");
        assertThatThrownBy(() -> ContentValidation.topics(List.of("x".repeat(41))))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    void titleAndDescriptionAreRequired() {
        assertThat(ContentValidation.title("  标题  ")).isEqualTo("标题");
        assertThatThrownBy(() -> ContentValidation.title(" "))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getErrorCode())
                .isEqualTo(ErrorCode.VALIDATION_FAILED);
        assertThatThrownBy(() -> ContentValidation.description("")).isInstanceOf(BusinessException.class);
    }

    @Test
    void mediaIdsAreDedupedAndCapped() {
        assertThat(ContentValidation.mediaIds(List.of("m1", "m1", "m2"))).containsExactly("m1", "m2");
        List<String> tooMany = java.util.stream.IntStream.range(0, 19).mapToObj(index -> "m" + index).toList();
        assertThatThrownBy(() -> ContentValidation.mediaIds(tooMany))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("图片最多");
    }

    @Test
    void rejectionRequiresReason() {
        assertThat(ContentValidation.reviewReason("APPROVED", "")).isNull();
        assertThatThrownBy(() -> ContentValidation.reviewReason("REJECTED", "  "))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("理由");
        assertThat(ContentValidation.reviewReason("REJECTED", "品牌名与资料不符")).isEqualTo("品牌名与资料不符");
    }
}
