package cn.itence.geo.mix;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.jcodec.api.FrameGrab;
import org.jcodec.api.awt.AWTSequenceEncoder;
import org.jcodec.common.io.NIOUtils;
import org.jcodec.scale.AWTUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import cn.itence.geo.common.error.BusinessException;
import cn.itence.geo.common.error.ErrorCode;

/**
 * 本地合成替身：取每段素材首帧做画面，按目标规格与时长编码成真实 MP4（无音轨），
 * 标题与字幕用 Java2D 烧进画面。接 FFmpeg 或外部合成服务时替换 {@link VideoComposer} 实现即可。
 */
@Component
@ConditionalOnProperty(name = "geo.video.provider", havingValue = "stub", matchIfMissing = true)
public class StubVideoComposer implements VideoComposer {

    private static final Logger log = LoggerFactory.getLogger(StubVideoComposer.class);
    private static final Pattern SPEC = Pattern.compile("^(\\d{3,4})x(\\d{3,4})$");
    /** 5fps 足够验证链路，又不会让本地编码拖太久。 */
    private static final int FPS = 5;
    private static final Color BRAND = new Color(35, 105, 81);

    @Override
    public Composed compose(ComposeRequest request) {
        int[] size = dimensions(request.spec());
        int width = size[0];
        int height = size[1];
        List<BufferedImage> covers = new ArrayList<>();
        for (Clip clip : request.clips()) {
            covers.add(coverOf(clip, width, height));
        }
        if (covers.isEmpty()) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "至少需要 1 段素材才能合成");
        }
        int totalFrames = Math.max(FPS, request.durationSeconds() * FPS);
        int perClip = Math.max(1, totalFrames / covers.size());
        File temp = null;
        try {
            temp = File.createTempFile("video-mix-", ".mp4");
            AWTSequenceEncoder encoder = AWTSequenceEncoder.createSequenceEncoder(temp, FPS);
            int rendered = 0;
            for (BufferedImage cover : covers) {
                for (int index = 0; index < perClip && rendered < totalFrames; index++, rendered++) {
                    encoder.encodeImage(frame(cover, request, width, height, rendered, totalFrames));
                }
            }
            encoder.finish();
            byte[] bytes = Files.readAllBytes(temp.toPath());
            long durationMs = Math.round(rendered * 1000.0 / FPS);
            return new Composed(bytes, "video/mp4", width, height, durationMs);
        } catch (IOException ex) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "视频合成失败：" + ex.getMessage());
        } finally {
            if (temp != null && !temp.delete()) {
                temp.deleteOnExit();
            }
        }
    }

    /** 规格与素材校验一致：边长 200～2048，取偶数满足编码器要求。 */
    private int[] dimensions(String spec) {
        Matcher matcher = SPEC.matcher(spec == null ? "" : spec.trim().toLowerCase());
        if (!matcher.matches()) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "视频规格格式应为 宽x高，例如 1080x1920");
        }
        int width = Integer.parseInt(matcher.group(1)) & ~1;
        int height = Integer.parseInt(matcher.group(2)) & ~1;
        if (width < 200 || height < 200 || width > 2048 || height > 2048) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "视频规格需在 200～2048 像素之间");
        }
        return new int[] {width, height};
    }

    /** 取素材首帧并按 cover 缩放；解析不了就用品牌色渐变兜底，不让单段坏素材拖垮整批。 */
    private BufferedImage coverOf(Clip clip, int width, int height) {
        BufferedImage source = null;
        File temp = null;
        try {
            temp = File.createTempFile("video-clip-", ".mp4");
            Files.write(temp.toPath(), clip.bytes());
            FrameGrab grab = FrameGrab.createFrameGrab(NIOUtils.readableChannel(temp));
            var picture = grab.getNativeFrame();
            if (picture != null) {
                source = AWTUtil.toBufferedImage(picture);
            }
        } catch (Exception ex) {
            log.warn("取素材首帧失败 asset={}: {}", clip.assetId(), ex.getMessage());
        } finally {
            if (temp != null && !temp.delete()) {
                temp.deleteOnExit();
            }
        }
        BufferedImage canvas = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = canvas.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                    RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            if (source == null) {
                graphics.setPaint(new GradientPaint(0, 0, BRAND, width, height, new Color(24, 62, 56)));
                graphics.fillRect(0, 0, width, height);
            } else {
                double scale = Math.max((double) width / source.getWidth(), (double) height / source.getHeight());
                int scaledWidth = (int) Math.round(source.getWidth() * scale);
                int scaledHeight = (int) Math.round(source.getHeight() * scale);
                graphics.drawImage(source, (width - scaledWidth) / 2, (height - scaledHeight) / 2, scaledWidth,
                        scaledHeight, null);
            }
        } finally {
            graphics.dispose();
        }
        return canvas;
    }

    /** 叠加标题条与字幕，标题只在开头出现，字幕按时间在底部滚动显示。 */
    private BufferedImage frame(BufferedImage cover, ComposeRequest request, int width, int height, int index,
                                int totalFrames) {
        BufferedImage frame = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = frame.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,
                    RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            graphics.drawImage(cover, 0, 0, null);

            if (request.title() != null && !request.title().isBlank() && index < FPS * 2) {
                int bandHeight = Math.max(32, height / 8);
                graphics.setColor(new Color(0, 0, 0, 110));
                graphics.fillRect(0, 0, width, bandHeight);
                graphics.setColor(Color.WHITE);
                graphics.setFont(new Font(Font.SANS_SERIF, Font.BOLD, Math.max(16, width / 18)));
                graphics.drawString(clip(request.title(), 18), width / 20, bandHeight / 2 + width / 60);
            }

            if (request.subtitleEnabled() && request.subtitle() != null && !request.subtitle().isBlank()) {
                String subtitle = clip(request.subtitle(), 40);
                int fontSize = Math.max(12, width / 26);
                graphics.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, fontSize));
                int bandHeight = fontSize * 2;
                graphics.setColor(new Color(0, 0, 0, 130));
                graphics.fillRect(0, height - bandHeight, width, bandHeight);
                graphics.setColor(new Color(240, 248, 244));
                graphics.drawString(subtitle, width / 20, height - fontSize);
            }

            graphics.setColor(new Color(255, 255, 255, 40));
            graphics.setStroke(new BasicStroke(Math.max(2, width / 300)));
            graphics.drawRect(2, 2, width - 4, height - 4);
        } finally {
            graphics.dispose();
        }
        return frame;
    }

    private String clip(String value, int max) {
        String trimmed = value.trim();
        return trimmed.length() > max ? trimmed.substring(0, max) : trimmed;
    }
}
