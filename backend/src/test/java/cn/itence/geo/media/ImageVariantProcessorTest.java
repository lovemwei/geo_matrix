package cn.itence.geo.media;

import static org.assertj.core.api.Assertions.assertThat;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.Test;

/** 图片派生：尺寸上限、JPEG 输出与非图片判定。 */
class ImageVariantProcessorTest {

    private final ImageVariantProcessor processor = new ImageVariantProcessor();

    @Test
    void thumbnailFitsMaxEdge() throws Exception {
        ImageVariantProcessor.Variant variant = processor.thumbnail(png(1200, 900));
        assertThat(variant).isNotNull();
        assertThat(variant.width()).isEqualTo(320);
        assertThat(variant.height()).isEqualTo(240);
        assertThat(variant.contentType()).isEqualTo("image/jpeg");
        assertThat(isJpeg(variant.bytes())).isTrue();
    }

    @Test
    void compressedFitsMaxEdgeAndKeepsAspect() throws Exception {
        ImageVariantProcessor.Variant variant = processor.compressed(png(2400, 1600));
        assertThat(variant).isNotNull();
        assertThat(variant.width()).isEqualTo(1080);
        assertThat(variant.height()).isEqualTo(720);
        assertThat(variant.bytes().length).isLessThan(2400 * 1600);
    }

    @Test
    void smallImageIsNotUpscaled() throws Exception {
        ImageVariantProcessor.Variant variant = processor.thumbnail(png(200, 100));
        assertThat(variant.width()).isEqualTo(200);
        assertThat(variant.height()).isEqualTo(100);
    }

    @Test
    void nonImageReturnsNull() {
        assertThat(processor.thumbnail("not an image".getBytes())).isNull();
    }

    private byte[] png(int width, int height) throws Exception {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        java.awt.Graphics2D graphics = image.createGraphics();
        graphics.setColor(new java.awt.Color(24, 62, 56));
        graphics.fillRect(0, 0, width, height);
        graphics.dispose();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return out.toByteArray();
    }

    private boolean isJpeg(byte[] bytes) {
        return bytes.length > 3 && (bytes[0] & 0xFF) == 0xFF && (bytes[1] & 0xFF) == 0xD8;
    }
}
