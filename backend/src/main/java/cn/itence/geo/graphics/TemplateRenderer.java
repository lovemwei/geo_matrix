package cn.itence.geo.graphics;

import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import javax.imageio.ImageIO;

import org.springframework.stereotype.Component;

import cn.itence.geo.common.error.BusinessException;
import cn.itence.geo.common.error.ErrorCode;

/**
 * 模板渲染：按布局在画布上绘制背景与文本槽位（设计文档 §4、§7）。
 * 预览与成品走同一方法、同一组参数；字体使用 JDK 逻辑字体，不内嵌商用字体。
 */
@Component
public class TemplateRenderer {

    /** 实际字族：逻辑字体由 JDK 映射到系统字体，跨平台可用。 */
    static final String FONT_FAMILY = Font.SANS_SERIF;

    public record Rendered(byte[] bytes, int width, int height, String contentType) {
    }

    public Rendered render(TemplateLayout.Layout layout, int width, int height, Map<String, String> texts) {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = image.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,
                    RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            graphics.setColor(color(layout.background()));
            graphics.fillRect(0, 0, width, height);
            for (TemplateLayout.Slot slot : layout.slots()) {
                String text = texts.get(slot.field());
                if (text == null || text.isBlank()) {
                    continue;
                }
                drawSlot(graphics, slot, text.trim(), width, height);
            }
        } finally {
            graphics.dispose();
        }
        try {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            ImageIO.write(image, "png", buffer);
            return new Rendered(buffer.toByteArray(), width, height, "image/png");
        } catch (Exception ex) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "模板渲染失败");
        }
    }

    private void drawSlot(Graphics2D graphics, TemplateLayout.Slot slot, String text, int canvasWidth,
                          int canvasHeight) {
        Font font = new Font(FONT_FAMILY, "BOLD".equals(slot.weight()) ? Font.BOLD : Font.PLAIN, slot.fontSize());
        graphics.setFont(font);
        graphics.setColor(color(slot.color()));
        FontMetrics metrics = graphics.getFontMetrics(font);
        int maxWidth = (int) Math.round(slot.width() * canvasWidth);
        List<String> lines = wrap(metrics, text, maxWidth, slot.maxLines());
        int originX = (int) Math.round(slot.x() * canvasWidth);
        int baseline = (int) Math.round(slot.y() * canvasHeight) + metrics.getAscent();
        int lineHeight = (int) Math.round(slot.fontSize() * slot.lineSpacing());
        for (String line : lines) {
            int drawX = switch (slot.align()) {
                case "CENTER" -> originX + Math.max(0, (maxWidth - metrics.stringWidth(line)) / 2);
                case "RIGHT" -> originX + Math.max(0, maxWidth - metrics.stringWidth(line));
                default -> originX;
            };
            graphics.drawString(line, drawX, baseline);
            baseline += lineHeight;
        }
    }

    /** 按字符逐字换行（对中文更友好）；超出最大行数时在末行加省略号。 */
    List<String> wrap(FontMetrics metrics, String text, int maxWidth, int maxLines) {
        List<String> lines = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean truncated = false;
        for (int index = 0; index < text.length(); index++) {
            char character = text.charAt(index);
            if (character == '\n') {
                lines.add(current.toString());
                current.setLength(0);
                if (lines.size() >= maxLines) {
                    truncated = index < text.length() - 1;
                    break;
                }
                continue;
            }
            String candidate = current.toString() + character;
            if (metrics.stringWidth(candidate) > maxWidth && current.length() > 0) {
                lines.add(current.toString());
                current.setLength(0);
                if (lines.size() >= maxLines) {
                    truncated = true;
                    break;
                }
            }
            current.append(character);
        }
        if (current.length() > 0) {
            if (lines.size() < maxLines) {
                lines.add(current.toString());
            } else {
                truncated = true;
            }
        }
        if (truncated && !lines.isEmpty()) {
            int last = lines.size() - 1;
            String value = lines.get(last);
            while (value.length() > 0 && metrics.stringWidth(value + "…") > maxWidth) {
                value = value.substring(0, value.length() - 1);
            }
            lines.set(last, value + "…");
        }
        return lines;
    }

    private Color color(String hex) {
        return new Color(Integer.parseInt(hex.substring(1), 16));
    }
}
