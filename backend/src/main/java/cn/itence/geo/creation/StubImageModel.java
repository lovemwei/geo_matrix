package cn.itence.geo.creation;

import java.awt.Color;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.imageio.ImageIO;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import cn.itence.geo.common.error.BusinessException;
import cn.itence.geo.common.error.ErrorCode;

/**
 * 本地图片替身：按规格生成渐变底图，保证尺寸与格式真实可用。
 * 生产替换为真实出图服务时保持同一端口即可。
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
        try {
            BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
            Graphics2D graphics = image.createGraphics();
            try {
                int paletteIndex = Math.floorMod(index + Objects.hashCode(prompt) + 31 * Objects.hashCode(contextPrompt),
                        PALETTE.length);
                Color from = PALETTE[paletteIndex];
                Color to = PALETTE[(paletteIndex + 2) % PALETTE.length];
                graphics.setPaint(new GradientPaint(0, 0, from, width, height, to));
                graphics.fillRect(0, 0, width, height);
                graphics.setColor(new Color(255, 255, 255, 36));
                int band = Math.max(24, width / 12);
                for (int offset = -height; offset < width; offset += band * 2) {
                    graphics.fillPolygon(new int[] {offset, offset + band, offset + band + height, offset + height},
                            new int[] {0, 0, height, height}, 4);
                }
            } finally {
                graphics.dispose();
            }
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            ImageIO.write(image, "png", buffer);
            return new Rendered(buffer.toByteArray(), width, height, "image/png");
        } catch (Exception ex) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "图片生成失败");
        }
    }
}
