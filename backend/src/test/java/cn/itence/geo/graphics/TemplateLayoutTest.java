package cn.itence.geo.graphics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;

import cn.itence.geo.common.error.BusinessException;

/** 模板布局校验：字段、坐标、字号、颜色与槽位数量都在入库前收敛。 */
class TemplateLayoutTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void defaultsAreValidAndNormalizable() throws Exception {
        TemplateLayout.Layout layout = TemplateLayout.defaults();
        TemplateLayout.Layout parsed = TemplateLayout.parse(mapper.readTree(
                mapper.writeValueAsString(TemplateLayout.toJson(layout))));
        assertThat(parsed.background()).isEqualTo("#23694F");
        assertThat(parsed.slots()).hasSize(3);
        assertThat(parsed.slots().get(0).field()).isEqualTo("TITLE");
    }

    @Test
    void normalizesFieldAndColorCase() throws Exception {
        var node = mapper.readTree("""
                {"background":"#1a2b3c","slots":[{"field":"title","color":"#ffffff","fontSize":40}]}
                """);
        TemplateLayout.Layout layout = TemplateLayout.parse(node);
        assertThat(layout.background()).isEqualTo("#1A2B3C");
        assertThat(layout.slots().get(0).field()).isEqualTo("TITLE");
        assertThat(layout.slots().get(0).color()).isEqualTo("#FFFFFF");
        assertThat(layout.slots().get(0).maxLines()).isEqualTo(3);
    }

    @Test
    void rejectsInvalidLayouts() throws Exception {
        assertThatThrownBy(() -> TemplateLayout.parse(mapper.readTree("""
                {"background":"red","slots":[{"field":"TITLE"}]}
                """))).isInstanceOf(BusinessException.class).hasMessageContaining("背景色");

        assertThatThrownBy(() -> TemplateLayout.parse(mapper.readTree("""
                {"slots":[]}
                """))).isInstanceOf(BusinessException.class).hasMessageContaining("1～6");

        assertThatThrownBy(() -> TemplateLayout.parse(mapper.readTree("""
                {"slots":[{"field":"UNKNOWN"}]}
                """))).isInstanceOf(BusinessException.class).hasMessageContaining("TITLE");

        assertThatThrownBy(() -> TemplateLayout.parse(mapper.readTree("""
                {"slots":[{"field":"TITLE"},{"field":"TITLE"}]}
                """))).isInstanceOf(BusinessException.class).hasMessageContaining("同一字段");

        assertThatThrownBy(() -> TemplateLayout.parse(mapper.readTree("""
                {"slots":[{"field":"TITLE","x":0.5,"width":0.8}]}
                """))).isInstanceOf(BusinessException.class).hasMessageContaining("画布");

        assertThatThrownBy(() -> TemplateLayout.parse(mapper.readTree("""
                {"slots":[{"field":"TITLE","fontSize":4}]}
                """))).isInstanceOf(BusinessException.class).hasMessageContaining("字号");

        assertThatThrownBy(() -> TemplateLayout.parse(mapper.readTree("""
                {"slots":[{"field":"TITLE","align":"JUSTIFY"}]}
                """))).isInstanceOf(BusinessException.class).hasMessageContaining("对齐");

        assertThatThrownBy(() -> TemplateLayout.parse(mapper.readTree("""
                {"slots":[{"field":"TITLE","maxLines":9}]}
                """))).isInstanceOf(BusinessException.class).hasMessageContaining("最大行数");

        assertThatThrownBy(() -> TemplateLayout.parse(mapper.readTree("""
                {"slots":[{"field":"TITLE","x":"0.1"}]}
                """))).isInstanceOf(BusinessException.class).hasMessageContaining("需为数字");
    }
}
