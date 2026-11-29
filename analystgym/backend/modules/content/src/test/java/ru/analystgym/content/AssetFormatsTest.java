package ru.analystgym.content;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

import static org.assertj.core.api.Assertions.assertThat;

class AssetFormatsTest {
    /** PNG принимается по байтам и проверяется на предел пикселей. */
    @Test
    void validatesRasterWithBoundedDimensions() throws IOException {
        byte[] bytes = png();
        var image = file("image/png", bytes);

        assertThat(AssetFormats.detect(image)).isEqualTo(AssetFormats.PNG);
        assertThat(AssetFormats.PNG.validate(image, 64)).isTrue();
        assertThat(AssetFormats.PNG.validate(image, 63)).isFalse();
        var truncated = file("image/png", Arrays.copyOf(bytes, 40));
        assertThat(AssetFormats.PNG.validate(truncated, 64)).isFalse();
    }

    /** Тип файла нельзя выбрать одной заменой MIME или расширения. */
    @Test
    void comparesDeclaredMimeToActualFormat() throws IOException {
        assertThat(AssetFormats.detect(file("application/octet-stream", png()))).isEqualTo(AssetFormats.PNG);
        assertThat(AssetFormats.detect(file("image/jpeg", png()))).isNull();
        assertThat(AssetFormats.detect(file("text/html", "<p>Lesson</p>".getBytes(StandardCharsets.UTF_8)))).isNull();
        assertThat(AssetFormats.detect(file("image/svg+xml", "<svg/>".getBytes(StandardCharsets.UTF_8)))).isNull();
        assertThat(AssetFormats.detect(file("image/png", new byte[] {1, 2, 3}))).isNull();
    }

    /** Контейнер MP4 с обрывом данных отклоняется даже при корректном заголовке. */
    @Test
    void verifiesMp4ContainerLength() throws IOException {
        byte[] bytes;
        try (var buffer = new ByteArrayOutputStream(); var data = new DataOutputStream(buffer)) {
            data.writeInt(16);
            data.writeBytes("ftypisom");
            data.writeInt(0);
            data.writeInt(9);
            data.writeBytes("moov");
            data.writeByte(1);
            data.writeInt(9);
            data.writeBytes("mdat");
            data.writeByte(2);
            bytes = buffer.toByteArray();
        }
        var video = file("video/mp4", bytes);
        var truncated = file("video/mp4", Arrays.copyOf(bytes, bytes.length - 1));
        assertThat(AssetFormats.detect(video)).isEqualTo(AssetFormats.MP4);
        assertThat(AssetFormats.MP4.validate(video, 1)).isTrue();
        assertThat(AssetFormats.MP4.validate(truncated, 1)).isFalse();
    }

    /** Чужая бинарная кодировка не публикуется как текстовый материал. */
    @Test
    void rejectsInvalidUtf8Attachments() throws IOException {
        var correctlyEncoded = file("text/plain", "Материал".getBytes(StandardCharsets.UTF_8));
        var invalidEncoding = file("text/plain", new byte[] {(byte) 0xc3, 0x20});
        assertThat(AssetFormats.detect(correctlyEncoded)).isEqualTo(AssetFormats.TEXT);
        assertThat(AssetFormats.TEXT.validate(correctlyEncoded, 1)).isTrue();
        assertThat(AssetFormats.TEXT.validate(invalidEncoding, 1)).isFalse();
        assertThat(AssetFormats.TEXT.inline).isFalse();
    }

    private static MockMultipartFile file(String mime, byte[] bytes) {
        return new MockMultipartFile("file", "lesson", mime, bytes);
    }

    private static byte[] png() throws IOException {
        var image = new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB);
        try (var buffer = new ByteArrayOutputStream()) {
            ImageIO.write(image, "png", buffer);
            return buffer.toByteArray();
        }
    }
}
