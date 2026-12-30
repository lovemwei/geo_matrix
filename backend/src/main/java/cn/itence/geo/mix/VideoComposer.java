package cn.itence.geo.mix;

import java.util.List;

/**
 * 视频合成端口：本地替身用 jcodec 编码，接 FFmpeg 或外部合成服务时实现同一接口即可。
 * 输入端只依赖素材字节与目标规格，不依赖平台细节。
 */
public interface VideoComposer {

    /** 一段素材：字节 + 实际类型，替身取首帧做画面。 */
    record Clip(String assetId, byte[] bytes, String contentType) {
    }

    record ComposeRequest(List<Clip> clips, String title, String subtitle, String spec, int durationSeconds,
                          boolean subtitleEnabled) {
    }

    record Composed(byte[] bytes, String contentType, int width, int height, long durationMs) {
    }

    Composed compose(ComposeRequest request);
}
