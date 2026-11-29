package ru.analystgym.content;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpRange;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/** HTTP API авторских файлов и выдача медиа с проверкой прав на урок. */
@RestController
@RequestMapping("/api/assets")
public class AssetController {
    private final AssetService assets;

    /** Подключает хранилище файлов уроков. */
    public AssetController(AssetService assets) {
        this.assets = assets;
    }

    /** Принимает multipart, возвращает результат проверки с идентификатором файла. */
    @PostMapping(path = "/uploads", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<AssetService.Status> upload(@AuthenticationPrincipal UUID actor,
            @RequestParam String purpose, @RequestParam MultipartFile file) throws IOException {
        var uploaded = assets.upload(actor, purpose, file);
        HttpStatus status = uploaded.state().equals("ready") ? HttpStatus.CREATED : HttpStatus.UNPROCESSABLE_ENTITY;
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).body(uploaded);
    }

    /** Показывает редактору результат серверной валидации. */
    @GetMapping("/{id}/status")
    public ResponseEntity<AssetService.Status> status(@PathVariable UUID id, @AuthenticationPrincipal UUID actor) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(assets.status(id, actor));
    }

    /** Отдаёт готовый файл целиком либо один запрошенный диапазон. */
    @GetMapping("/{id}/content")
    public void content(@PathVariable UUID id, @AuthenticationPrincipal UUID actor,
            @RequestHeader(name = HttpHeaders.RANGE, required = false) String requestedRange,
            HttpServletRequest request, HttpServletResponse response) throws IOException {
        var asset = assets.readable(id, actor);
        var format = AssetFormats.forMime(asset.mimeType());
        response.setHeader(HttpHeaders.ACCEPT_RANGES, "bytes");
        response.setHeader(HttpHeaders.CACHE_CONTROL, CacheControl.noStore().getHeaderValue());
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setHeader("Content-Security-Policy", "default-src 'none'; sandbox");
        response.setHeader("Cross-Origin-Resource-Policy", "same-origin");
        long start = 0;
        long length = asset.sizeBytes();
        // Без валидатора сервер не обещает условную выдачу части ресурса.
        if (requestedRange != null && request.getHeader(HttpHeaders.IF_RANGE) == null) {
            try {
                List<HttpRange> ranges = HttpRange.parseRanges(requestedRange);
                if (ranges.size() != 1) {
                    throw new IllegalArgumentException("Допускается один диапазон");
                }
                HttpRange range = ranges.getFirst();
                start = range.getRangeStart(asset.sizeBytes());
                long end = range.getRangeEnd(asset.sizeBytes());
                if (start >= asset.sizeBytes() || end < start) {
                    throw new IllegalArgumentException("Диапазон за пределами файла");
                }
                length = end - start + 1;
                response.setStatus(HttpStatus.PARTIAL_CONTENT.value());
                response.setHeader(HttpHeaders.CONTENT_RANGE, "bytes " + start + "-" + end + "/" + asset.sizeBytes());
            } catch (IllegalArgumentException ex) {
                response.setStatus(HttpStatus.REQUESTED_RANGE_NOT_SATISFIABLE.value());
                response.setHeader(HttpHeaders.CONTENT_RANGE, "bytes */" + asset.sizeBytes());
                response.setContentLength(0);
                return;
            }
        }
        response.setContentType(asset.mimeType());
        response.setContentLengthLong(length);
        var disposition = format.inline ? ContentDisposition.inline() : ContentDisposition.attachment();
        response.setHeader(HttpHeaders.CONTENT_DISPOSITION, disposition.filename("asset" + format.extension).build().toString());
        if (!request.getMethod().equals("HEAD")) {
            assets.copy(asset, start, length, response.getOutputStream());
        }
    }
}
