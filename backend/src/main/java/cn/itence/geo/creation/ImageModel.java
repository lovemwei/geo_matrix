package cn.itence.geo.creation;

import java.util.List;

/** 图片生成端口：返回 PNG 字节与像素尺寸。 */
public interface ImageModel {

    record Rendered(byte[] bytes, int width, int height, String contentType) {
    }

    Rendered render(String spec, int index);

    default Rendered render(String spec, int index, String prompt, String contextPrompt) {
        return render(spec, index);
    }

    /**
     * 带参考图的生成：图生图把参考图作为构图起点，文生图时 references 为空。
     * 默认实现忽略参考图，真实模型适配器需要覆盖该方法。
     */
    default Rendered render(String spec, int index, String prompt, String negativePrompt, List<byte[]> references) {
        return render(spec, index, prompt, null);
    }
}
