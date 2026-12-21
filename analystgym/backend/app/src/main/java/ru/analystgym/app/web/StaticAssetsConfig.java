package ru.analystgym.app.web;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.util.DigestUtils;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Кеш статики. Без явных заголовков Spring Security ставит на всё no-store,
 * и каждое открытие задачи заново качало библиотеки диаграмм (12 МБ).
 */
@Configuration
public class StaticAssetsConfig implements WebMvcConfigurer {

    private final Map<String, String> etags = new ConcurrentHashMap<>();

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        // Сторонние библиотеки: в ссылке есть ?v=<хеш содержимого>, поэтому новый файл — это новый адрес.
        // Совпадение хеша с файлом проверяет tasks-mockup/tests/vendor-assets.test.cjs.
        registry.addResourceHandler("/assets/vendor/**")
                .addResourceLocations("classpath:/static/assets/vendor/")
                .setCacheControl(CacheControl.maxAge(Duration.ofDays(365)).cachePublic().immutable())
                .setUseLastModified(false)
                .setEtagGenerator(this::etag);
        // Свой код и стили меняются с релизом: браузер хранит копию, но каждый раз сверяет её (304 без тела).
        registry.addResourceHandler("/assets/**")
                .addResourceLocations("classpath:/static/assets/")
                .setCacheControl(CacheControl.noCache().cachePublic())
                .setUseLastModified(false)
                .setEtagGenerator(this::etag);
    }

    /**
     * Метка по содержимому, а не по дате: после отката релиза дата файла старше, чем у копии в браузере,
     * и сверка по Last-Modified оставила бы пользователю новый скрипт со старым сервером.
     * Метка слабая (W/), потому что ответы с сильной меткой Tomcat не сжимает.
     */
    private String etag(Resource resource) {
        try {
            // Дата в ключе нужна bootRun: файл на диске меняется без перезапуска.
            return etags.computeIfAbsent(resource.getURL() + "@" + resource.lastModified(), key -> {
                try (var body = resource.getInputStream()) {
                    return "W/\"" + DigestUtils.md5DigestAsHex(body) + "\"";
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
