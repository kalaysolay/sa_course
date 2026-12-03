package ru.analystgym.labs.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.net.http.HttpRequest.BodyPublisher;
import java.net.http.HttpRequest.BodyPublishers;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Set;
import java.util.UUID;

/** Формирует контролируемый HTTP-поток из закрытого payload служебного lease. */
final class ApplicationsSupervisorTransfer {
    private static final Set<String> FILE_TYPES = Set.of("image/png", "image/jpeg", "application/pdf", "text/plain");
    private static final Set<String> RAW_TYPES = Set.of("application/json", "application/merge-patch+json",
            "text/plain", "application/xml", "application/octet-stream", "application/x-www-form-urlencoded");
    static final String OCTETS = "application/octet-stream";

    record Body(String type, BodyPublisher stream) { }

    private ApplicationsSupervisorTransfer() { }

    static Body from(JsonNode body, String method, String path, int requestBytes, int fileBytes) {
        String mode = string(body, "mode", 20);
        return switch (mode) {
            case "none" -> new Body(null, BodyPublishers.noBody());
            case "raw" -> raw(body, requestBytes);
            case "binary" -> {
                if (!"POST".equals(method) || !"/echo".equals(path)) {
                    throw new IllegalArgumentException("Бинарное тело допустимо в эхо-запросе");
                }
                keys(body, "mode", "mediaType", "bytesBase64", "sha256");
                if (!OCTETS.equals(string(body, "mediaType", 80))) {
                    throw new IllegalArgumentException("Неверный MIME бинарного запроса");
                }
                yield new Body(OCTETS, BodyPublishers.ofByteArray(bytes(body, Math.min(requestBytes, fileBytes))));
            }
            case "multipart" -> {
                if (!"POST".equals(method) || !path.matches("/applications/[A-Za-z0-9%._~-]{1,150}/attachments")) {
                    throw new IllegalArgumentException("Файл допустим в маршруте вложений");
                }
                yield multipart(body, fileBytes);
            }
            default -> throw new IllegalArgumentException("Режим тела не входит в учебный профиль");
        };
    }

    static void download(ObjectNode result, ObjectNode body, String media, byte[] bytes, int fileBytes) throws IOException {
        if (bytes.length > fileBytes) throw new IOException("Превышен лимит передачи файла в приложение");
        if (!FILE_TYPES.contains(media) && !OCTETS.equals(media)) throw new IOException("Неизвестный формат бинарного ответа");
        body.put("sizeBytes", bytes.length);
        // Эту часть получает только доверенный обработчик результата. Публичная модель строится приложением.
        result.putObject("download").put("mediaType", media).put("sizeBytes", bytes.length)
                .put("sha256", HexFormat.of().formatHex(digest(bytes)))
                .put("bytesBase64", Base64.getEncoder().encodeToString(bytes));
    }

    private static Body raw(JsonNode body, int requestBytes) {
        String media = string(body, "mediaType", 80);
        byte[] bytes = string(body, "text", requestBytes).getBytes(StandardCharsets.UTF_8);
        if (bytes.length > requestBytes || !RAW_TYPES.contains(media)) {
            throw new IllegalArgumentException("Тело вне учебного профиля");
        }
        return new Body(media, BodyPublishers.ofByteArray(bytes));
    }

    private static Body multipart(JsonNode body, int maxBytes) {
        keys(body, "mode", "title", "file");
        String title = string(body, "title", 480);
        byte[] titleBytes = title.getBytes(StandardCharsets.UTF_8);
        if (titleBytes.length > 480) throw new IllegalArgumentException("Слишком длинное название вложения");
        JsonNode file = body.path("file");
        keys(file, "mediaType", "bytesBase64", "sha256");
        String media = string(file, "mediaType", 80);
        if (!FILE_TYPES.contains(media)) throw new IllegalArgumentException("Формат вложения вне учебного профиля");
        byte[] bytes = bytes(file, maxBytes);
        String boundary = "analystgym-" + UUID.randomUUID();
        String titleHead = "--" + boundary + "\r\nContent-Disposition: form-data; name=\"title\"\r\n\r\n";
        String fileHead = "\r\n--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"attachment\"\r\n"
                + "Content-Type: " + media + "\r\n\r\n";
        String end = "\r\n--" + boundary + "--\r\n";
        return new Body("multipart/form-data; boundary=" + boundary, BodyPublishers.concat(
                BodyPublishers.ofByteArray(titleHead.getBytes(StandardCharsets.US_ASCII)),
                BodyPublishers.ofByteArray(titleBytes),
                BodyPublishers.ofByteArray(fileHead.getBytes(StandardCharsets.US_ASCII)),
                BodyPublishers.ofByteArray(bytes),
                BodyPublishers.ofByteArray(end.getBytes(StandardCharsets.US_ASCII))));
    }

    private static byte[] bytes(JsonNode file, int limit) {
        int encodedLimit = ((limit + 2) / 3) * 4;
        String encoded = string(file, "bytesBase64", encodedLimit);
        String expected = string(file, "sha256", 64);
        if (encoded.length() % 4 != 0 || !expected.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("Неверный формат служебной передачи файла");
        }
        byte[] bytes = Base64.getDecoder().decode(encoded);
        if (bytes.length > limit || !MessageDigest.isEqual(digest(bytes), HexFormat.of().parseHex(expected))) {
            throw new IllegalArgumentException("Файл выходит за лимит или не совпадает с сохранённой версией");
        }
        return bytes;
    }

    private static byte[] digest(byte[] bytes) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("Контрольная сумма недоступна", ex);
        }
    }

    private static void keys(JsonNode node, String... allowed) {
        if (!node.isObject()) throw new IllegalArgumentException("Ожидается объект служебного файла");
        var keys = Set.of(allowed);
        node.fieldNames().forEachRemaining(field -> {
            if (!keys.contains(field)) throw new IllegalArgumentException("Неизвестное поле служебного файла");
        });
    }

    private static String string(JsonNode node, String field, int max) {
        var value = node.path(field);
        if (!value.isTextual() || value.textValue().length() > max) {
            throw new IllegalArgumentException("Некорректное поле служебного тела");
        }
        return value.textValue();
    }
}
