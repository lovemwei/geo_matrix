package cn.itence.geo.media;

import static org.assertj.core.api.Assertions.assertThat;

import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;

import org.jcodec.api.awt.AWTSequenceEncoder;
import org.junit.jupiter.api.Test;

/** 视频探测：用 jcodec 现场编码一段 MP4，验证时长、分辨率与封面帧。 */
class VideoProbeTest {

    private final VideoProbe probe = new VideoProbe();

    @Test
    void readsDurationSizeAndCoverFrame() throws Exception {
        byte[] mp4 = encodeMp4(640, 360, 10);
        VideoProbe.Result result = probe.probe(mp4);
        assertThat(result).isNotNull();
        assertThat(result.width()).isEqualTo(640);
        assertThat(result.height()).isEqualTo(360);
        assertThat(result.durationMs()).isBetween(800L, 1300L);
        assertThat(result.coverFrame()).isNotNull();
        assertThat(result.coverFrame().getWidth()).isEqualTo(640);
    }

    @Test
    void rejectsNonMp4Content() {
        assertThat(probe.probe("not a video".getBytes())).isNull();
    }

    /** 生成 1 秒、指定分辨率与帧率的 H.264 MP4，作为测试夹具。 */
    static byte[] encodeMp4(int width, int height, int fps) throws Exception {
        Path temp = Files.createTempFile("geo-fixture-", ".mp4");
        try {
            AWTSequenceEncoder encoder = AWTSequenceEncoder.createSequenceEncoder(temp.toFile(), fps);
            BufferedImage frame = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
            java.awt.Graphics2D graphics = frame.createGraphics();
            for (int index = 0; index < fps; index++) {
                graphics.setColor(new java.awt.Color(24, 62, 56, 255));
                graphics.fillRect(0, 0, width, height);
                graphics.setColor(java.awt.Color.WHITE);
                graphics.fillOval(20 + index * 8, 40, 60, 60);
                encoder.encodeImage(frame);
            }
            graphics.dispose();
            encoder.finish();
            return Files.readAllBytes(temp);
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}
