package ru.analystgym.content;

import java.io.IOException;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import ru.analystgym.identity.repo.UserRepository;
import ru.analystgym.identity.security.Roles;

/** Загрузка, проверка и выдача неизменяемых медиа учебного контента. */
@Service
public class AssetService {
    private static final int CHUNK_BYTES = 1024 * 1024;

    /** Модули программы и редактора предоставляют доступ через текущий release/preview. */
    public interface Access {
        /** Проверяет право читать файл. У гостя userId равен null. */
        boolean canRead(UUID assetId, UUID userId);
    }

    /** Результат проверки загрузки без внутреннего пути или ключа хранения. */
    public record Status(UUID id, String state, String mimeType, long sizeBytes, String error) {}

    private record Capacity(long ownerBytes, long totalBytes, long ownerFiles, long totalFiles) {}

    private final JdbcTemplate jdbc;
    private final UserRepository users;
    private final ObjectProvider<Access> access;
    private final long maxImageBytes;
    private final long maxAttachmentBytes;
    private final long maxVideoBytes;
    private final long maxOwnerBytes;
    private final long maxTotalBytes;
    private final long maxImagePixels;
    private final long maxOwnerFiles;
    private final long maxTotalFiles;

    /** Подключает общий лимит хранилища и чтение через действующие права на контент. */
    public AssetService(
            JdbcTemplate jdbc, UserRepository users, ObjectProvider<Access> access,
            @Value("${content.assets.max-image-bytes:5242880}") long maxImageBytes,
            @Value("${content.assets.max-attachment-bytes:10485760}") long maxAttachmentBytes,
            @Value("${content.assets.max-video-bytes:209715200}") long maxVideoBytes,
            @Value("${content.assets.max-owner-bytes:1073741824}") long maxOwnerBytes,
            @Value("${content.assets.max-total-bytes:5368709120}") long maxTotalBytes,
            @Value("${content.assets.max-image-pixels:25000000}") long maxImagePixels,
            @Value("${content.assets.max-owner-files:512}") long maxOwnerFiles,
            @Value("${content.assets.max-total-files:4096}") long maxTotalFiles) {
        if (maxImageBytes < 1 || maxAttachmentBytes < 1 || maxVideoBytes < 1 || maxImagePixels < 1
                || maxOwnerBytes < Math.max(maxVideoBytes, Math.max(maxImageBytes, maxAttachmentBytes))
                || maxTotalBytes < maxOwnerBytes || maxOwnerFiles < 1 || maxTotalFiles < maxOwnerFiles
                || maxTotalBytes > Long.MAX_VALUE / 2) {
            throw new IllegalArgumentException("Несогласованные лимиты content.assets");
        }
        this.jdbc = jdbc;
        this.users = users;
        this.access = access;
        this.maxImageBytes = maxImageBytes;
        this.maxAttachmentBytes = maxAttachmentBytes;
        this.maxVideoBytes = maxVideoBytes;
        this.maxOwnerBytes = maxOwnerBytes;
        this.maxTotalBytes = maxTotalBytes;
        this.maxImagePixels = maxImagePixels;
        this.maxOwnerFiles = maxOwnerFiles;
        this.maxTotalFiles = maxTotalFiles;
    }

    /** Валидирует загруженный файл и фиксирует его содержимое и контрольную сумму атомарно. */
    @Transactional(rollbackFor = IOException.class, timeoutString = "${content.assets.write-timeout-seconds:60}")
    public Status upload(UUID actor, String purpose, MultipartFile file) throws IOException {
        if (!isEditor(actor)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
        if (!"author_content".equals(purpose)) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "unsupported_asset_purpose");
        }
        long size = file.getSize();
        if (size < 1) {
            return rejected(actor, size, "empty_asset");
        }
        if (size > Math.max(maxVideoBytes, Math.max(maxImageBytes, maxAttachmentBytes))) {
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "asset_too_large");
        }
        AssetFormats format = AssetFormats.detect(file);
        if (format == null) {
            return rejected(actor, size, "unsupported_asset_format");
        }
        if (size > maxFileBytes(format)) {
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "asset_too_large");
        }
        if (!format.validate(file, maxImagePixels)) {
            return rejected(actor, size, "invalid_asset_content");
        }

        reserveCapacity(actor, size);
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO lesson_assets (id, owner_id, mime_type, size_bytes, state)
                VALUES (?, ?, ?, ?, 'staged')
                """, id, actor, format.mime, size);
        var digest = sha256();
        try (var input = file.getInputStream()) {
            long remaining = size;
            int chunkNumber = 0;
            while (remaining > 0) {
                int expected = (int) Math.min(remaining, CHUNK_BYTES);
                byte[] chunk = input.readNBytes(expected);
                if (chunk.length != expected) {
                    throw new IOException("Размер загруженного файла изменился");
                }
                digest.update(chunk);
                jdbc.update("""
                        INSERT INTO lesson_asset_chunks (asset_id, chunk_number, payload)
                        VALUES (?, ?, ?)
                        """, id, chunkNumber++, chunk);
                remaining -= chunk.length;
            }
            if (input.read() != -1) {
                throw new IOException("Размер загруженного файла изменился");
            }
        }
        jdbc.update("UPDATE lesson_assets SET state = 'ready', checksum = ? WHERE id = ?", digest.digest(), id);
        return new Status(id, "ready", format.mime, size, null);
    }

    /** Статус загрузки виден редакторам общего каталога. */
    public Status status(UUID id, UUID actor) {
        if (!isEditor(actor)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
        return find(id);
    }

    /** Проверяет, что доступный редактору файл готов и подходит для указанного блока. */
    public Status requireReady(UUID id, String... acceptedMimeTypes) {
        Status asset = findOrNull(id);
        if (asset == null || !asset.state().equals("ready")
                || (acceptedMimeTypes.length > 0 && !Arrays.asList(acceptedMimeTypes).contains(asset.mimeType()))) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "asset_not_ready_or_incompatible");
        }
        return asset;
    }

    /** Выбирает готовый файл с учётом текущей роли либо доступа к его релизу/preview. */
    public Status readable(UUID id, UUID actor) {
        Status asset = find(id);
        if (!asset.state().equals("ready")
                || (!isEditor(actor) && access.stream().noneMatch(grant -> grant.canRead(id, actor)))) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        return asset;
    }

    /** Передаёт диапазон частями. Соединение с PostgreSQL освобождается до записи клиенту. */
    public void copy(Status asset, long start, long length, OutputStream out) throws IOException {
        long position = start;
        long end = start + length;
        while (position < end) {
            byte[] chunk = jdbc.queryForObject("""
                    SELECT payload FROM lesson_asset_chunks WHERE asset_id = ? AND chunk_number = ?
                    """, byte[].class, asset.id(), Math.toIntExact(position / CHUNK_BYTES));
            int offset = (int) (position % CHUNK_BYTES);
            int count = (int) Math.min(end - position, chunk.length - offset);
            if (count <= 0) {
                throw new IOException("Неполное содержимое файла");
            }
            out.write(chunk, offset, count);
            position += count;
        }
    }

    private boolean isEditor(UUID actor) {
        return actor != null && users.findById(actor).map(user ->
                Roles.METHODIST.equals(user.getRole()) || Roles.SUPERADMIN.equals(user.getRole())).orElse(false);
    }

    private Status find(UUID id) {
        Status result = findOrNull(id);
        if (result == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        return result;
    }

    private Status findOrNull(UUID id) {
        return jdbc.query("""
                SELECT id, state, mime_type, size_bytes, failure_code FROM lesson_assets WHERE id = ?
                """, (rs, row) -> new Status(rs.getObject("id", UUID.class), rs.getString("state"),
                rs.getString("mime_type"), rs.getLong("size_bytes"), rs.getString("failure_code")), id)
                .stream().findFirst().orElse(null);
    }

    private Status rejected(UUID actor, long size, String code) {
        reserveCapacity(actor, 0);
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO lesson_assets (id, owner_id, size_bytes, state, failure_code)
                VALUES (?, ?, ?, 'failed', ?)
                """, id, actor, size, code);
        return new Status(id, "failed", null, size, code);
    }

    private void reserveCapacity(UUID actor, long size) {
        jdbc.queryForObject("SELECT singleton FROM lesson_asset_capacity FOR UPDATE", Boolean.class);
        Capacity usage = jdbc.queryForObject("""
                SELECT coalesce(sum(size_bytes) FILTER (WHERE owner_id = ? AND state <> 'failed'), 0) AS owner_bytes,
                    coalesce(sum(size_bytes) FILTER (WHERE state <> 'failed'), 0) AS total_bytes,
                    count(*) FILTER (WHERE owner_id = ?) AS owner_files,
                    count(*) AS total_files
                FROM lesson_assets
                """, (rs, row) -> new Capacity(rs.getLong("owner_bytes"), rs.getLong("total_bytes"),
                rs.getLong("owner_files"), rs.getLong("total_files")), actor, actor);
        if (usage.ownerBytes() + size > maxOwnerBytes || usage.totalBytes() + size > maxTotalBytes
                || usage.ownerFiles() >= maxOwnerFiles || usage.totalFiles() >= maxTotalFiles) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "asset_quota_exceeded");
        }
    }

    private long maxFileBytes(AssetFormats format) {
        return switch (format) {
            case PNG, JPEG, WEBP -> maxImageBytes;
            case MP4, WEBM -> maxVideoBytes;
            case PDF, VTT, CSV, TEXT -> maxAttachmentBytes;
        };
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
