package cn.itence.geo.media;

import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.jcodec.api.FrameGrab;
import org.jcodec.common.io.NIOUtils;
import org.jcodec.common.model.Picture;
import org.jcodec.scale.AWTUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 视频探测：读取 MP4/MOV 的时长与分辨率，并用 jcodec 抽一帧作封面。
 * 时长与尺寸直接解析容器盒子（mvhd/tkhd），不依赖外部 ffmpeg；解帧失败只影响封面。
 */
@Component
public class VideoProbe {

    private static final Logger log = LoggerFactory.getLogger(VideoProbe.class);

    public record Result(long durationMs, int width, int height, BufferedImage coverFrame) {
    }

    public Result probe(byte[] content) {
        long[] duration = new long[1];
        int[] size = new int[2];
        if (!parseContainer(content, duration, size)) {
            return null;
        }
        Path temp = null;
        BufferedImage cover = null;
        try {
            temp = Files.createTempFile("geo-video-", ".mp4");
            Files.write(temp, content);
            double seconds = Math.min(1.0, Math.max(0.0, duration[0] / 2000.0));
            cover = grabFrame(temp.toFile(), seconds);
        } catch (Exception ex) {
            log.debug("视频临时文件处理失败: {}", ex.getMessage());
        } finally {
            if (temp != null) {
                try {
                    Files.deleteIfExists(temp);
                } catch (Exception ignored) {
                    // 清理失败不影响结果
                }
            }
        }
        return new Result(duration[0], size[0], size[1], cover);
    }

    /** 解析 mvhd 的 timescale/duration 与第一个非零尺寸的 tkhd（16.16 定点）。 */
    boolean parseContainer(byte[] content, long[] durationOut, int[] sizeOut) {
        int mvhd = indexOf(content, "mvhd");
        if (mvhd < 0) {
            return false;
        }
        int version = content[mvhd + 4] & 0xFF;
        long timescale;
        long duration;
        try {
            ByteBuffer buffer = ByteBuffer.wrap(content);
            // mvhd 的 tag 位置 p 之后：p+4 版本/标志，p+8 创建时间……
            if (version == 1) {
                timescale = buffer.getInt(mvhd + 24) & 0xFFFFFFFFL;
                duration = buffer.getLong(mvhd + 28);
            } else {
                timescale = buffer.getInt(mvhd + 16) & 0xFFFFFFFFL;
                duration = buffer.getInt(mvhd + 20) & 0xFFFFFFFFL;
            }
        } catch (IndexOutOfBoundsException ex) {
            return false;
        }
        if (timescale <= 0) {
            return false;
        }
        durationOut[0] = Math.round(duration * 1000.0 / timescale);

        int cursor = 0;
        while (true) {
            int tkhd = indexOf(content, "tkhd", cursor);
            if (tkhd < 0) {
                break;
            }
            cursor = tkhd + 4;
            if (tkhd < 4) {
                continue;
            }
            ByteBuffer buffer = ByteBuffer.wrap(content);
            int boxSize = buffer.getInt(tkhd - 4);
            int boxEnd = tkhd - 4 + boxSize;
            if (boxSize < 8 || boxEnd > content.length) {
                continue;
            }
            int width = Math.round(buffer.getInt(boxEnd - 8) / 65536.0f);
            int height = Math.round(buffer.getInt(boxEnd - 4) / 65536.0f);
            if (width > 0 && height > 0) {
                sizeOut[0] = width;
                sizeOut[1] = height;
                return true;
            }
        }
        return false;
    }

    private int indexOf(byte[] content, String tag, int from) {
        byte[] needle = tag.getBytes(StandardCharsets.US_ASCII);
        outer:
        for (int index = Math.max(0, from); index <= content.length - needle.length; index++) {
            for (int offset = 0; offset < needle.length; offset++) {
                if (content[index + offset] != needle[offset]) {
                    continue outer;
                }
            }
            return index;
        }
        return -1;
    }

    private int indexOf(byte[] content, String tag) {
        return indexOf(content, tag, 0);
    }

    private BufferedImage grabFrame(File file, double seconds) {
        try {
            FrameGrab grab = FrameGrab.createFrameGrab(NIOUtils.readableChannel(file));
            grab.seekToSecondPrecise(seconds);
            Picture picture = grab.getNativeFrame();
            return picture == null ? null : AWTUtil.toBufferedImage(picture);
        } catch (Exception ex) {
            log.debug("封面帧抽取失败: {}", ex.getMessage());
            return null;
        }
    }
}
