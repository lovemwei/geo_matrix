package cn.itence.geo.creation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.junit.jupiter.api.Test;

import cn.itence.geo.common.error.BusinessException;
import cn.itence.geo.common.error.ErrorCode;

/** 创作估算、数量上限与本地替身模型的边界。 */
class CreationRulesTest {

    private final GrainProperties prices = new GrainProperties();

    @Test
    void quotePricesEachKindAndSumsTotal() {
        GrainService service = new GrainService(new GrainRepository(null), prices, null);
        GrainService.Quote quote = service.quote(3, 2, 1, 1);
        assertThat(quote.total()).isEqualTo(3 * 1 + 2 * 1 + 1 * 2 + 1 * 10);
        assertThat(quote.unitPrices()).containsEntry("IMAGE", 10L);
        assertThat(quote.subtotals()).containsEntry("DESCRIPTION", 2L);
    }

    @Test
    void countsRejectEmptyAndOversizedRequests() {
        assertThatThrownBy(() -> new CreationService.Counts(0, 0, 0, 0).normalized())
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("至少要生成");
        assertThatThrownBy(() -> new CreationService.Counts(51, 0, 0, 0).normalized())
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("上限");
        assertThat(new CreationService.Counts(1, 0, 0, 0).normalized().titles()).isEqualTo(1);
    }

    @Test
    void stubTextModelIsDeterministicAndRespectsLengths() {
        StubTextModel model = new StubTextModel();
        TextModel.GenerationContext context = new TextModel.GenerationContext("某某家政", "某某家政",
                "保洁与家电清洗", "十年经验、持证上岗", "某小区 200 户开荒保洁", "企业官网",
                "开荒保洁", "成都", "LOCAL", 300);
        List<String> first = model.generate("TITLE", context, List.of(1, 2, 3));
        List<String> second = model.generate("TITLE", context, List.of(1, 2, 3));
        assertThat(first).isEqualTo(second);
        assertThat(first).allSatisfy(title -> assertThat(title.length()).isBetween(6, 60));
        assertThat(first).anySatisfy(title -> assertThat(title).contains("成都"));

        List<String> topics = model.generate("TOPIC", context, List.of(1, 2, 3, 4, 5));
        assertThat(topics).allSatisfy(topic -> assertThat(topic.length()).isBetween(2, 40));

        String description = model.generate("DESCRIPTION", context, List.of(1)).get(0);
        assertThat(description.length()).isBetween(300, 340);
        assertThat(description).contains("某某家政").contains("资料来源");
    }

    @Test
    void stubImageModelHonoursSpecAndBounds() {
        StubImageModel model = new StubImageModel();
        ImageModel.Rendered image = model.render("1080x1350", 0);
        assertThat(image.width()).isEqualTo(1080);
        assertThat(image.height()).isEqualTo(1350);
        assertThat(image.contentType()).isEqualTo("image/png");
        assertThat(image.bytes().length).isGreaterThan(1000);

        assertThatThrownBy(() -> model.render("100x100", 0))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getErrorCode())
                .isEqualTo(ErrorCode.VALIDATION_FAILED);
        assertThatThrownBy(() -> model.render("big", 0)).isInstanceOf(BusinessException.class);
    }
}
