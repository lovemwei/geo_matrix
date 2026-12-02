package cn.itence.geo.creation;

/** 图片生成端口：返回 PNG 字节与像素尺寸。 */
public interface ImageModel {

    record Rendered(byte[] bytes, int width, int height, String contentType) {
    }

    Rendered render(String spec, int index);

    default Rendered render(String spec, int index, String prompt, String contextPrompt) {
        return render(spec, index);
    }
}
