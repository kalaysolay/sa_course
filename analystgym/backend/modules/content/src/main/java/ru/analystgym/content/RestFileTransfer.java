package ru.analystgym.content;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.HexFormat;
import java.util.UUID;
import java.util.function.Predicate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/** Подготавливает только готовый файл с разрешённой ссылкой для закрытого REST lease. */
@Component
public class RestFileTransfer {
    private static final String[] FILE_TYPES = {"image/png", "image/jpeg", "application/pdf", "text/plain"};
    private final AssetService assets;
    private final int maxFileBytes;
    private final int maxRawBytes;

    /** Использует пределы локального шлюза и запрашивает части файла только после проверки размера. */
    public RestFileTransfer(AssetService assets,
                            @Value("${labs.rest.gateway-max-file-bytes:786432}") int maxFileBytes,
                            @Value("${labs.rest.max-request-bytes:131072}") int maxRawBytes) {
        if (maxFileBytes < 1 || maxFileBytes > 786432 || maxRawBytes < 1) {
            throw new IllegalArgumentException("Некорректные пределы файлов REST-шлюза");
        }
        this.assets = assets;
        this.maxFileBytes = maxFileBytes;
        this.maxRawBytes = maxRawBytes;
    }

    /** Валидация готовности, типа и размера нужна уже при сохранении авторского размещения. */
    public void validate(RestDefinition.FileUse use) {
        available(use);
    }

    /** В закрытом запросе заменяет ссылку проверенными байтами и хешем, явное разрешение обязательно. */
    public ObjectNode expand(ObjectNode request, Predicate<UUID> allowed) {
        var original = request.path("body");
        var reference = RestDefinition.fileUse(original, "command.body");
        if (reference.isEmpty()) return request;
        var use = reference.get();
        if (!allowed.test(use.assetId())) throw LessonProblem.missing();
        var asset = available(use);
        var bytes = new ByteArrayOutputStream(Math.toIntExact(asset.sizeBytes()));
        try {
            assets.copy(asset, 0, asset.sizeBytes(), bytes);
        } catch (IOException ex) {
            throw new IllegalStateException("Не удалось прочитать закреплённый файл", ex);
        }
        byte[] content = bytes.toByteArray();
        if (content.length != asset.sizeBytes()) throw new IllegalStateException("Неполный файл REST-запроса");

        var body = request.putObject("body").put("mode", use.mode());
        var payload = body;
        if (use.mode().equals("multipart")) {
            body.put("title", original.path("title").asText());
            payload = body.putObject("file").put("mediaType", asset.mimeType());
        } else {
            body.put("mediaType", "application/octet-stream");
        }
        payload.put("bytesBase64", Base64.getEncoder().encodeToString(content));
        payload.put("sha256", digest(content));
        return request;
    }

    private AssetService.Status available(RestDefinition.FileUse use) {
        AssetService.Status asset;
        try {
            asset = assets.requireReady(use.assetId(), FILE_TYPES);
        } catch (ResponseStatusException ex) {
            throw LessonProblem.invalid(use.path(), "Выберите проверенный PNG, JPEG, PDF или текстовый файл");
        }
        int limit = use.mode().equals("binary") ? Math.min(maxRawBytes, maxFileBytes) : maxFileBytes;
        if (asset.sizeBytes() > limit) {
            throw LessonProblem.invalid(use.path(), "Файл превышает предел этого действия");
        }
        return asset;
    }

    private static String digest(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("Контрольная сумма REST-файла недоступна", ex);
        }
    }
}
