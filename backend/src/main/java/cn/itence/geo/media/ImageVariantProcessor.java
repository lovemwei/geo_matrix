package cn.itence.geo.media;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Iterator;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.MemoryCacheImageOutputStream;

import org.springframework.stereotype.Component;

/**
 * 图片派生：按最长边缩放并输出 JPEG，兼顾体积与清晰度。
 * 纯 JDK ImageIO，不引第三方图像库；不是图片的素材返回 null，由调用方记为不可派生。
 */
@Component
public class ImageVariantProcessor {

    static final int THUMBNAIL_MAX_EDGE = 320;
    static final int COMPRESSED_MAX_EDGE = 1080;
    private static final float THUMBNAIL_QUALITY = 0.8f;
    private static final float COMPRESSED_QUALITY = 0.82f;

    public record Variant(byte[] bytes, String contentType, int width, int height) {
    }

    public Variant thumbnail(byte[] original) {
        return scale(original, THUMBNAIL_MAX_EDGE, THUMBNAIL_QUALITY);
    }

    public Variant compressed(byte[] original) {
        return scale(original, COMPRESSED_MAX_EDGE, COMPRESSED_QUALITY);
    }

    /** 封面帧等已有 BufferedImage 的缩放入口，与图片派生共用同一套缩放与编码。 */
    public Variant fromImage(BufferedImage source, int maxEdge, float quality) {
        if (source == null) {
            return null;
        }
        return scaleImage(source, maxEdge, quality);
    }

    Variant scale(byte[] original, int maxEdge, float quality) {
        BufferedImage source;
        try {
            source = ImageIO.read(new ByteArrayInputStream(original));
        } catch (IOException ex) {
            return null;
        }
        if (source == null || source.getWidth() <= 0 || source.getHeight() <= 0) {
            return null;
        }
        return scaleImage(source, maxEdge, quality);
    }

    private Variant scaleImage(BufferedImage source, int maxEdge, float quality) {
        double scale = Math.min(1.0, (double) maxEdge / Math.max(source.getWidth(), source.getHeight()));
        int width = Math.max(1, (int) Math.round(source.getWidth() * scale));
        int height = Math.max(1, (int) Math.round(source.getHeight() * scale));
        BufferedImage target = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        java.awt.Graphics2D graphics = target.createGraphics();
        try {
            graphics.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION,
                    java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            graphics.setRenderingHint(java.awt.RenderingHints.KEY_RENDERING,
                    java.awt.RenderingHints.VALUE_RENDER_QUALITY);
            // JPEG 不支持透明通道，先铺白底
            graphics.setColor(java.awt.Color.WHITE);
            graphics.fillRect(0, 0, width, height);
            graphics.drawImage(source, 0, 0, width, height, null);
        } finally {
            graphics.dispose();
        }
        byte[] bytes = writeJpeg(target, quality);
        return bytes == null ? null : new Variant(bytes, "image/jpeg", width, height);
    }

    private byte[] writeJpeg(BufferedImage image, float quality) {
        Iterator<ImageWriter> writers = ImageIO.getImageWritersByFormatName("jpeg");
        if (!writers.hasNext()) {
            return null;
        }
        ImageWriter writer = writers.next();
        try (ByteArrayOutputStream out = new ByteArrayOutputStream();
             MemoryCacheImageOutputStream stream = new MemoryCacheImageOutputStream(out)) {
            writer.setOutput(stream);
            ImageWriteParam param = writer.getDefaultWriteParam();
            if (param.canWriteCompressed()) {
                param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                param.setCompressionQuality(Math.max(0.1f, Math.min(1.0f, quality)));
            }
            writer.write(null, new IIOImage(image, null, null), param);
            stream.flush();
            return out.toByteArray();
        } catch (IOException ex) {
            return null;
        } finally {
            writer.dispose();
        }
    }
}
