package cn.itence.geo.graphics;

import static org.assertj.core.api.Assertions.assertThat;

import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.util.List;
import java.util.Map;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.Test;

/** 模板渲染：画布尺寸、背景色、文本换行与截断。 */
class TemplateRendererTest {

    private final TemplateRenderer renderer = new TemplateRenderer();

    @Test
    void rendersPngWithLayoutSizeAndBackground() throws Exception {
        TemplateLayout.Layout layout = TemplateLayout.defaults();
        TemplateRenderer.Rendered rendered = renderer.render(layout, 600, 400,
                Map.of("TITLE", "本地疏通管道怎么选", "DESCRIPTION", "持证上岗、明码标价", "BRAND", "示例品牌"));

        BufferedImage image = ImageIO.read(new ByteArrayInputStream(rendered.bytes()));
        assertThat(rendered.contentType()).isEqualTo("image/png");
        assertThat(image.getWidth()).isEqualTo(600);
        assertThat(image.getHeight()).isEqualTo(400);
        assertThat(new Color(image.getRGB(2, 2))).isEqualTo(new Color(0x23694F));
        // 标题区域应出现非背景像素（文字已绘制）
        int background = new Color(0x23694F).getRGB();
        boolean hasText = false;
        for (int x = 48; x < 552 && !hasText; x += 2) {
            for (int y = 60; y < 200; y += 2) {
                if (image.getRGB(x, y) != background) {
                    hasText = true;
                    break;
                }
            }
        }
        assertThat(hasText).isTrue();
    }

    @Test
    void wrapsLongTextAndTruncatesWithEllipsis() {
        FontMetrics metrics = metrics();
        List<String> lines = renderer.wrap(metrics, "很长的标题".repeat(40), 120, 2);
        assertThat(lines).hasSize(2);
        assertThat(lines.get(1)).endsWith("…");
        for (String line : lines) {
            assertThat(metrics.stringWidth(line)).isLessThanOrEqualTo(120 + 12);
        }
    }

    @Test
    void honoursExplicitLineBreaks() {
        FontMetrics metrics = metrics();
        List<String> lines = renderer.wrap(metrics, "第一行\n第二行", 400, 4);
        assertThat(lines).containsExactly("第一行", "第二行");
    }

    private FontMetrics metrics() {
        BufferedImage image = new BufferedImage(10, 10, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = image.createGraphics();
        FontMetrics metrics = graphics.getFontMetrics(new Font(TemplateRenderer.FONT_FAMILY, Font.BOLD, 20));
        graphics.dispose();
        return metrics;
    }
}
