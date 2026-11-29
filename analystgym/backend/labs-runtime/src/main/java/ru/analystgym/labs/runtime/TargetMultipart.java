package ru.analystgym.labs.runtime;

import com.sun.net.httpserver.HttpExchange;
import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Locale;

/** Узкий multipart-контракт шаблона: один файл и одно UTF-8 название. */
final class TargetMultipart {
    private static final byte[] CRLF = {'\r', '\n'};
    private static final byte[] HEADER_END = {'\r', '\n', '\r', '\n'};

    record Upload(String title, String media, byte[] bytes) { }
    private TargetMultipart() { }

    static Upload read(HttpExchange exchange, TargetAuth.Operation operation, int maxFile, int maxBody) throws IOException {
        String contentType = TargetAuth.single(exchange.getRequestHeaders(), "Content-Type");
        if (!"multipart/form-data".equals(TargetRequests.mediaType(contentType))) {
            throw new TargetProblem(415, "unsupported_media_type", "Ожидается multipart/form-data");
        }
        String[] type = contentType.split(";", -1);
        if (type.length != 2 || !type[1].strip().startsWith("boundary=")) throw invalid();
        String boundary = unquote(type[1].strip().substring("boundary=".length()));
        if (!boundary.matches("[A-Za-z0-9'()+_,./:=? -]{1,70}") || boundary.endsWith(" ")) throw invalid();
        byte[] body = TargetRequests.body(exchange, maxBody, operation);
        byte[] first = ("--" + boundary + "\r\n").getBytes(StandardCharsets.US_ASCII);
        byte[] separator = ("\r\n--" + boundary).getBytes(StandardCharsets.US_ASCII);
        if (!at(body, 0, first)) throw invalid();
        int position = first.length;
        byte[] bytes = null;
        String title = null;
        String media = null;
        for (int part = 0; part < 2; part++) {
            int endHeaders = find(body, HEADER_END, position, Math.min(body.length, position + 4096));
            if (endHeaders < 0) throw invalid();
            var headers = new HashMap<String, String>();
            for (String header : new String(body, position, endHeaders - position, StandardCharsets.US_ASCII).split("\r\n")) {
                int colon = header.indexOf(':');
                if (colon < 1 || headers.putIfAbsent(header.substring(0, colon).toLowerCase(Locale.ROOT),
                        header.substring(colon + 1).strip()) != null) throw invalid();
            }
            if (headers.keySet().stream().anyMatch(name -> !name.equals("content-disposition") && !name.equals("content-type"))) {
                throw invalid();
            }
            String name = name(headers.get("content-disposition"));
            int content = endHeaders + HEADER_END.length;
            int end = nextBoundary(body, separator, content);
            if (end < 0) throw invalid();
            if ("file".equals(name) && bytes == null) {
                if (end - content > maxFile) throw new TargetProblem(413, "payload_too_large", "Файл превышает лимит");
                bytes = Arrays.copyOfRange(body, content, end);
                media = TargetRequests.mediaType(headers.get("content-type"));
                validateFile(media, bytes);
            } else if ("title".equals(name) && title == null && end - content <= 480) {
                try {
                    title = TargetRequests.utf8(Arrays.copyOfRange(body, content, end)).strip();
                } catch (CharacterCodingException ex) {
                    throw invalid();
                }
                if (title.isBlank() || title.codePointCount(0, title.length()) > 120
                        || title.codePoints().anyMatch(Character::isISOControl)) throw invalid();
            } else throw invalid();
            position = end + separator.length;
            if (part == 0) {
                if (!at(body, position, CRLF)) throw invalid();
                position += CRLF.length;
            }
        }
        if (bytes == null || title == null || !(at(body, position, new byte[]{'-', '-'}) &&
                (body.length == position + 2 || body.length == position + 4 && at(body, position + 2, CRLF)))) throw invalid();
        return new Upload(title, media, bytes);
    }

    private static String name(String disposition) {
        if (disposition == null) throw invalid();
        String[] fields = disposition.split(";", -1);
        if (fields.length < 2 || fields.length > 3 || !"form-data".equalsIgnoreCase(fields[0].strip())) throw invalid();
        String field = fields[1].strip();
        if (!field.startsWith("name=")) throw invalid();
        String name = unquote(field.substring(5));
        if (fields.length == 3 && (!name.equals("file") || !fields[2].strip().startsWith("filename="))) throw invalid();
        return name;
    }

    private static void validateFile(String media, byte[] value) {
        boolean accepted = value.length != 0 && switch (media) {
            case "image/png" -> at(value, 0, new byte[]{(byte) 137, 80, 78, 71, 13, 10, 26, 10});
            case "image/jpeg" -> at(value, 0, new byte[]{(byte) 255, (byte) 216, (byte) 255});
            case "application/pdf" -> at(value, 0, "%PDF-".getBytes(StandardCharsets.US_ASCII));
            case "text/plain" -> isPlain(value);
            default -> false;
        };
        if (!accepted) throw new TargetProblem(415, "unsupported_attachment", "Формат вложения не поддерживается");
    }

    private static boolean isPlain(byte[] value) {
        try {
            return TargetRequests.utf8(value).codePoints().noneMatch(ch -> Character.isISOControl(ch)
                    && ch != '\n' && ch != '\r' && ch != '\t');
        } catch (CharacterCodingException ex) {
            return false;
        }
    }

    private static String unquote(String text) {
        return text.length() > 1 && text.startsWith("\"") && text.endsWith("\"") ? text.substring(1, text.length() - 1) : text;
    }

    private static int nextBoundary(byte[] body, byte[] separator, int start) {
        int candidate = find(body, separator, start, body.length);
        while (candidate >= 0) {
            int next = candidate + separator.length;
            if (at(body, next, CRLF) || at(body, next, new byte[]{'-', '-'})) return candidate;
            candidate = find(body, separator, candidate + 1, body.length);
        }
        return -1;
    }

    private static int find(byte[] array, byte[] pattern, int start, int limit) {
        for (int position = start; position <= limit - pattern.length; position++) {
            if (at(array, position, pattern)) return position;
        }
        return -1;
    }

    private static boolean at(byte[] data, int position, byte[] pattern) {
        return position < data.length && position + pattern.length <= data.length
                && Arrays.equals(data, position, position + pattern.length, pattern, 0, pattern.length);
    }

    private static TargetProblem invalid() {
        return new TargetProblem(400, "invalid_multipart", "Передайте одну часть file и одну часть title");
    }
}
