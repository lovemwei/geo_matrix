package cn.itence.geo.creation;

import java.awt.Color;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.List;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.imageio.ImageIO;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import cn.itence.geo.common.error.BusinessException;
import cn.itence.geo.common.error.ErrorCode;

/**
 * 本地图片替身：按规格生成渐变底图，保证尺寸与格式真实可用；有参考图时先把参考图铺满画布再叠加纹理，
 * 让图生图在本地也能产出可辨识的成品。生产替换为真实出图服务时保持同一端口即可。
 */
@Component
@ConditionalOnProperty(name = "geo.model.image-provider", havingValue = "stub", matchIfMissing = true)
public class StubImageModel implements ImageModel {

    private static final Pattern SPEC = Pattern.compile("^(\\d{2,4})x(\\d{2,4})$");
    private static final Color[] PALETTE = {
            new Color(35, 105, 81), new Color(24, 62, 56), new Color(141, 204, 138),
            new Color(72, 132, 118), new Color(47, 88, 74),
    };

    @Override
    public Rendered render(String spec, int index) {
        return render(spec, index, null, null);
    }

    @Override
    public Rendered render(String spec, int index, String prompt, String contextPrompt) {
        return draw(spec, index, prompt, contextPrompt, List.of());
    }

    @Override
    public Rendered render(String spec, int index, String prompt, String negativePrompt, List<byte[]> references) {
        return draw(spec, index, prompt, negativePrompt, references);
    }

    private Rendered draw(String spec, int index, String prompt, String variantPrompt, List<byte[]> references) {
        int[] size = dimensions(spec);
        int width = size[0];
        int height = size[1];
        try {
            BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
            Graphics2D graphics = image.createGraphics();
            try {
                graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                        RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                BufferedImage reference = firstDecodable(references);
                if (reference != null) {
                    drawCover(graphics, reference, width, height);
                } else {
                    paintGradient(graphics, width, height, index, prompt, variantPrompt);
                }
                graphics.setColor(new Color(255, 255, 255, 36));
                int band = Math.max(24, width / 12);
                for (int offset = -height; offset < width; offset += band * 2) {
                    graphics.fillPolygon(new int[] {offset, offset + band, offset + band + height, offset + height},
                            new int[] {0, 0, height, height}, 4);
                }
                if (reference != null) {
                    // 图生图留白边，便于在素材库一眼区分参考图与成品的合成结果
                    graphics.setColor(new Color(255, 255, 255, 90));
                    int inset = Math.max(6, width / 60);
                    graphics.drawRect(inset, inset, width - inset * 2, height - inset * 2);
                }
            } finally {
                graphics.dispose();
            }
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            ImageIO.write(image, "png", buffer);
            return new Rendered(buffer.toByteArray(), width, height, "image/png");
        } catch (BusinessException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "图片生成失败");
        }
    }

    private int[] dimensions(String spec) {
        int width = 1080;
        int height = 1080;
        if (spec != null && !spec.isBlank()) {
            Matcher matcher = SPEC.matcher(spec.trim().toLowerCase());
            if (!matcher.matches()) {
                throw new BusinessException(ErrorCode.VALIDATION_FAILED, "图片规格格式应为 宽x高，例如 1080x1350");
            }
            width = Integer.parseInt(matcher.group(1));
            height = Integer.parseInt(matcher.group(2));
            if (width < 200 || height < 200 || width > 2048 || height > 2048) {
                throw new BusinessException(ErrorCode.VALIDATION_FAILED, "图片规格需在 200～2048 像素之间");
            }
        }
        return new int[] {width, height};
    }

    private void paintGradient(Graphics2D graphics, int width, int height, int index, String prompt,
                               String variantPrompt) {
        int paletteIndex = Math.floorMod(index + Objects.hashCode(prompt) + 31 * Objects.hashCode(variantPrompt),
                PALETTE.length);
        Color from = PALETTE[paletteIndex];
        Color to = PALETTE[(paletteIndex + 2) % PALETTE.length];
        graphics.setPaint(new GradientPaint(0, 0, from, width, height, to));
        graphics.fillRect(0, 0, width, height);
    }

    /** 等比缩放到覆盖整张画布后居中裁剪，避免参考图被拉变形。 */
    private void drawCover(Graphics2D graphics, BufferedImage source, int width, int height) {
        double scale = Math.max((double) width / source.getWidth(), (double) height / source.getHeight());
        int scaledWidth = (int) Math.round(source.getWidth() * scale);
        int scaledHeight = (int) Math.round(source.getHeight() * scale);
        int offsetX = (width - scaledWidth) / 2;
        int offsetY = (height - scaledHeight) / 2;
        graphics.drawImage(source, offsetX, offsetY, scaledWidth, scaledHeight, null);
    }

    /** 参考图里有一张能解码就用它；全部失败时退回渐变，不让坏图阻断整批生成。 */
    private BufferedImage firstDecodable(List<byte[]> references) {
        if (references == null) {
            return null;
        }
        for (byte[] bytes : references) {
            if (bytes == null || bytes.length == 0) {
                continue;
            }
            try {
                BufferedImage image = ImageIO.read(new ByteArrayInputStream(bytes));
                if (image != null) {
                    return image;
                }
            } catch (Exception ignored) {
                // 单张参考图解码失败不影响其它参考图
            }
        }
        return null;
    }
}
