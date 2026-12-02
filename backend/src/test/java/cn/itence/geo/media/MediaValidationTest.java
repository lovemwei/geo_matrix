package cn.itence.geo.media;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

import cn.itence.geo.common.error.BusinessException;
import cn.itence.geo.common.error.ErrorCode;

/** 媒体入库前的结构校验（R02、R08 的格式与规格约束）。 */
class MediaValidationTest {

    private static final long IMAGE_MAX = 15L * 1024 * 1024;
    private static final long VIDEO_MAX = 200L * 1024 * 1024;

    @Test
    void acceptsSupportedImageAndVideoTypes() {
        assertThat(MediaValidation.requireContentType("IMAGE/PNG")).isEqualTo("image/png");
        assertThat(MediaValidation.requireContentType("video/mp4")).isEqualTo("video/mp4");
    }

    @Test
    void rejectsSvgAndUnknownTypes() {
        assertThatThrownBy(() -> MediaValidation.requireContentType("image/svg+xml"))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getErrorCode())
                .isEqualTo(ErrorCode.VALIDATION_FAILED);
        assertThatThrownBy(() -> MediaValidation.requireContentType("application/pdf"))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    void extensionMustMatchDeclaredType() {
        MediaValidation.requireExtensionMatches("banner.PNG", "image/png");
        assertThatThrownBy(() -> MediaValidation.requireExtensionMatches("banner.svg", "image/png"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("扩展名");
        assertThatThrownBy(() -> MediaValidation.requireExtensionMatches("payload.exe", "image/jpeg"))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    void fileNameCannotContainPathSeparators() {
        assertThatThrownBy(() -> MediaValidation.requireFileName("../../etc/passwd"))
                .isInstanceOf(BusinessException.class);
        assertThat(MediaValidation.requireFileName("  banner.png  ")).isEqualTo("banner.png");
    }

    @Test
    void sizeLimitsDifferByMediaKind() {
        assertThat(MediaValidation.maxBytesFor("image/png", IMAGE_MAX, VIDEO_MAX)).isEqualTo(IMAGE_MAX);
        assertThat(MediaValidation.maxBytesFor("video/mp4", IMAGE_MAX, VIDEO_MAX)).isEqualTo(VIDEO_MAX);
        assertThatThrownBy(() -> MediaValidation.requireSize("image/png", 16L * 1024 * 1024, IMAGE_MAX))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("上限");
        assertThatThrownBy(() -> MediaValidation.requireSize("image/png", 0, IMAGE_MAX))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    void objectKeyIsProjectScopedAndSanitized() {
        String key = MediaValidation.objectKey("proj-1", "asset-1", "活动 图 1.png");
        assertThat(key).isEqualTo("projects/proj-1/media/asset-1/_____1.png");
        assertThat(key).doesNotContain("..");
    }
}
