package ru.analystgym.content;

import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import org.springframework.http.MediaType;
import org.springframework.web.multipart.MultipartFile;

/** Допустимые форматы выбираются сервером по содержимому и подтверждаются заявленным MIME. */
enum AssetFormats {
    PNG("image/png", ".png", true),
    JPEG("image/jpeg", ".jpg", true),
    WEBP("image/webp", ".webp", true),
    MP4("video/mp4", ".mp4", true),
    WEBM("video/webm", ".webm", true),
    VTT("text/vtt", ".vtt", true),
    PDF("application/pdf", ".pdf", false),
    CSV("text/csv", ".csv", false),
    TEXT("text/plain", ".txt", false);

    final String mime;
    final String extension;
    final boolean inline;

    AssetFormats(String mime, String extension, boolean inline) {
        this.mime = mime;
        this.extension = extension;
        this.inline = inline;
    }

    static AssetFormats detect(MultipartFile file) throws IOException {
        byte[] prefix;
        try (var input = file.getInputStream()) {
            prefix = input.readNBytes(64);
        }
        String claimed = declaredMime(file.getContentType());
        AssetFormats detected = detectPrefix(prefix, claimed, file.getSize());
        return detected != null && (claimed.isEmpty() || claimed.equals("application/octet-stream")
                || claimed.equals(detected.mime)) ? detected : null;
    }

    private static AssetFormats detectPrefix(byte[] prefix, String claimed, long length) {
        if (startsWith(prefix, new byte[] {(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10})) {
            return PNG;
        }
        if (startsWith(prefix, new byte[] {(byte) 0xff, (byte) 0xd8, (byte) 0xff})) {
            return JPEG;
        }
        if (asciiAt(prefix, 0, "RIFF") && asciiAt(prefix, 8, "WEBP")
                && littleEndian(prefix, 4, 4) + 8 == length) {
            return WEBP;
        }
        if (asciiAt(prefix, 4, "ftyp") && validMp4Header(prefix, length)) {
            return MP4;
        }
        if (startsWith(prefix, new byte[] {0x1a, 0x45, (byte) 0xdf, (byte) 0xa3})) {
            return WEBM;
        }
        if (asciiAt(prefix, 0, "%PDF-")) {
            return PDF;
        }
        int textStart = startsWith(prefix, new byte[] {(byte) 0xef, (byte) 0xbb, (byte) 0xbf}) ? 3 : 0;
        if (asciiAt(prefix, textStart, "WEBVTT") && prefix.length > textStart + 6
                && "\r\n \t".indexOf(prefix[textStart + 6]) >= 0) {
            return VTT;
        }
        return switch (claimed) {
            case "text/csv" -> CSV;
            case "text/plain" -> TEXT;
            default -> null;
        };
    }

    boolean validate(MultipartFile file, long maxImagePixels) throws IOException {
        return switch (this) {
            case PNG, JPEG -> validateImage(file, maxImagePixels);
            case WEBP -> validateWebp(file, maxImagePixels);
            case TEXT, CSV, VTT -> validateText(file);
            case MP4 -> validateMp4(file);
            case WEBM -> validateWebm(file);
            case PDF -> true;
        };
    }

    static AssetFormats forMime(String mime) {
        return Arrays.stream(values()).filter(format -> format.mime.equals(mime)).findFirst().orElseThrow();
    }

    private static String declaredMime(String contentType) {
        if (contentType == null || contentType.isBlank()) {
            return "";
        }
        try {
            var parsed = MediaType.parseMediaType(contentType);
            return parsed.getType() + "/" + parsed.getSubtype();
        } catch (IllegalArgumentException ex) {
            return "invalid";
        }
    }

    private static boolean validMp4Header(byte[] bytes, long length) {
        if (bytes.length < 16) {
            return false;
        }
        long boxSize = 0;
        for (int index = 0; index < 4; index++) {
            boxSize = (boxSize << 8) | Byte.toUnsignedInt(bytes[index]);
        }
        String brand = new String(bytes, 8, 4, StandardCharsets.US_ASCII);
        return boxSize >= 16 && boxSize < length
                && (brand.startsWith("iso") || brand.startsWith("mp4")
                || brand.equals("avc1") || brand.equals("dash") || brand.equals("M4V "));
    }

    private boolean validateImage(MultipartFile file, long maximumPixels) {
        var readers = ImageIO.getImageReadersByMIMEType(mime);
        if (!readers.hasNext()) {
            return false;
        }
        var reader = readers.next();
        try (var raw = file.getInputStream(); var image = new MemoryCacheImageInputStream(raw)) {
            reader.setInput(image, true, true);
            int width = reader.getWidth(0);
            int height = reader.getHeight(0);
            if (!validDimensions(width, height, maximumPixels)) {
                return false;
            }
            // Lib JPEG может вернуть обрезанное изображение с предупреждением.
            boolean[] warned = {false};
            reader.addIIOReadWarningListener((source, warning) -> warned[0] = true);
            var params = reader.getDefaultReadParam();
            int step = Math.ceilDiv(Math.max(width, height), 256);
            params.setSourceSubsampling(step, step, 0, 0);
            return reader.read(0, params) != null && !warned[0];
        } catch (IOException | IllegalArgumentException ex) {
            return false;
        } finally {
            reader.dispose();
        }
    }

    private static boolean validateWebp(MultipartFile file, long maximumPixels) throws IOException {
        byte[] bytes;
        try (var input = file.getInputStream()) {
            bytes = input.readNBytes(30);
        }
        if (bytes.length < 25) {
            return false;
        }
        long chunkSize = littleEndian(bytes, 16, 4);
        if (chunkSize + 20 > file.getSize()) {
            return false;
        }
        if (asciiAt(bytes, 12, "VP8X") && bytes.length >= 30 && chunkSize == 10) {
            return validDimensions(littleEndian(bytes, 24, 3) + 1, littleEndian(bytes, 27, 3) + 1, maximumPixels)
                    && file.getSize() > 30;
        }
        if (asciiAt(bytes, 12, "VP8L") && bytes[20] == 0x2f && chunkSize > 5) {
            long dimensions = littleEndian(bytes, 21, 4);
            return validDimensions((dimensions & 0x3fff) + 1, ((dimensions >> 14) & 0x3fff) + 1, maximumPixels);
        }
        return asciiAt(bytes, 12, "VP8 ") && bytes.length >= 30 && chunkSize > 10
                && bytes[23] == (byte) 0x9d && bytes[24] == 1 && bytes[25] == 0x2a
                && validDimensions(littleEndian(bytes, 26, 2) & 0x3fff, littleEndian(bytes, 28, 2) & 0x3fff, maximumPixels);
    }

    private static boolean validateText(MultipartFile file) throws IOException {
        try (var reader = new InputStreamReader(file.getInputStream(), StandardCharsets.UTF_8.newDecoder())) {
            char[] buffer = new char[4096];
            int count;
            while ((count = reader.read(buffer)) != -1) {
                for (int i = 0; i < count; i++) {
                    char value = buffer[i];
                    if (Character.isISOControl(value) && value != '\t' && value != '\r' && value != '\n') {
                        return false;
                    }
                }
            }
            return true;
        } catch (CharacterCodingException ex) {
            return false;
        }
    }

    private static boolean validateMp4(MultipartFile file) throws IOException {
        boolean movie = false;
        boolean media = false;
        try (var input = new DataInputStream(file.getInputStream())) {
            long remaining = file.getSize();
            int boxes = 0;
            while (remaining >= 8 && boxes++ < 8192) {
                long box = Integer.toUnsignedLong(input.readInt());
                int type = input.readInt();
                int header = 8;
                if (box == 1) {
                    box = input.readLong();
                    header += 8;
                } else if (box == 0) {
                    box = remaining;
                }
                if (box < header || box > remaining) {
                    return false;
                }
                // Обязательные контейнер и медиаданные проверяются без декодирования кадров.
                movie |= type == 0x6d6f6f76 && box > header; // moov
                media |= type == 0x6d646174 && box > header; // mdat
                input.skipNBytes(box - header);
                remaining -= box;
            }
            return remaining == 0 && movie && media;
        } catch (EOFException ex) {
            return false;
        }
    }

    private static boolean validateWebm(MultipartFile file) throws IOException {
        try (var input = new DataInputStream(file.getInputStream())) {
            if (input.readInt() != 0x1a45dfa3) {
                return false;
            }
            long headerSize = ebmlSize(input);
            if (headerSize < 4 || headerSize > 4096 || headerSize >= file.getSize() - 9) {
                return false;
            }
            byte[] header = input.readNBytes((int) headerSize);
            // DocType кодируется как element 0x4282 с UTF-8 значением webm.
            boolean webm = new String(header, StandardCharsets.ISO_8859_1).contains("\u0042\u0082\u0084webm");
            if (!webm || input.readInt() != 0x18538067) {
                return false;
            }
            long segmentSize = ebmlSize(input);
            if (segmentSize < 0) {
                return input.read() != -1;
            }
            if (segmentSize == 0 || segmentSize > file.getSize()) {
                return false;
            }
            input.skipNBytes(segmentSize);
            return input.read() == -1;
        } catch (EOFException | IllegalArgumentException ex) {
            return false;
        }
    }

    private static long ebmlSize(DataInputStream input) throws IOException {
        int first = input.readUnsignedByte();
        if (first == 0) {
            throw new IllegalArgumentException("Неверный размер элемента EBML");
        }
        int length = Integer.numberOfLeadingZeros(first) - 24 + 1;
        long value = first & (0xff >> length);
        for (int index = 1; index < length; index++) {
            value = (value << 8) | input.readUnsignedByte();
        }
        return value == (1L << (7 * length)) - 1 ? -1 : value;
    }

    private static boolean validDimensions(long width, long height, long maxPixels) {
        return width > 0 && height > 0 && width * height <= maxPixels;
    }

    private static boolean asciiAt(byte[] bytes, int offset, String expected) {
        return bytes.length >= offset + expected.length()
                && expected.equals(new String(bytes, offset, expected.length(), StandardCharsets.US_ASCII));
    }

    private static boolean startsWith(byte[] bytes, byte[] prefix) {
        return bytes.length >= prefix.length && Arrays.equals(bytes, 0, prefix.length, prefix, 0, prefix.length);
    }

    private static long littleEndian(byte[] bytes, int offset, int count) {
        long value = 0;
        for (int index = count - 1; index >= 0; index--) {
            value = (value << 8) | Byte.toUnsignedInt(bytes[offset + index]);
        }
        return value;
    }
}
