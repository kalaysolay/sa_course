package ru.analystgym.app.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.http.HttpMessageConvertersAutoConfiguration;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.autoconfigure.security.servlet.SecurityAutoConfiguration;
import org.springframework.boot.autoconfigure.security.servlet.SecurityFilterAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.DispatcherServletAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.ServletWebServerFactoryAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.WebMvcAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;

/**
 * Настоящий Tomcat с application.yml, но без БД: сжатие в MockMvc не работает,
 * а no-store приходит из заголовков Spring Security, поэтому нужны оба.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        classes = StaticAssetsConfigTest.WebOnly.class)
class StaticAssetsConfigTest {

    @Configuration
    @Import(StaticAssetsConfig.class)
    @ImportAutoConfiguration({ServletWebServerFactoryAutoConfiguration.class, DispatcherServletAutoConfiguration.class,
            WebMvcAutoConfiguration.class, HttpMessageConvertersAutoConfiguration.class, JacksonAutoConfiguration.class,
            SecurityAutoConfiguration.class, SecurityFilterAutoConfiguration.class})
    static class WebOnly {
        @Bean
        SecurityFilterChain open(HttpSecurity http) throws Exception {
            return http.authorizeHttpRequests(auth -> auth.anyRequest().permitAll()).build();
        }
    }

    private static final String LIBRARY = "/assets/vendor/mermaid.min.js?v=test";
    private static final String OWN_CODE = "/assets/js/ui.js";

    @LocalServerPort int port;

    private HttpResponse<byte[]> get(String path, HttpClient.Version version, String... headers)
            throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).version(version);
        if (headers.length > 0) request.headers(headers);
        try (var client = HttpClient.newHttpClient()) {
            return client.send(request.build(), HttpResponse.BodyHandlers.ofByteArray());
        }
    }

    private HttpResponse<byte[]> get(String path, String... headers) throws IOException, InterruptedException {
        return get(path, HttpClient.Version.HTTP_1_1, headers);
    }

    /** Библиотека скачивается один раз: иначе каждое открытие схемы снова стоит мегабайты. */
    @Test
    void библиотекаКешируетсяНавсегдаИСжимается() throws Exception {
        var plain = get(LIBRARY);
        var packed = get(LIBRARY, "Accept-Encoding", "gzip");
        assertThat(plain.statusCode()).isEqualTo(200);
        assertThat(packed.headers().firstValue("Cache-Control").orElseThrow())
                .contains("max-age=31536000", "public", "immutable").doesNotContain("no-store");
        // Pragma/Expires от Spring Security тоже запретили бы кеш старым посредникам.
        assertThat(packed.headers().firstValue("Pragma")).isEmpty();
        assertThat(packed.headers().firstValue("Expires")).isEmpty();
        assertThat(packed.headers().firstValue("Content-Encoding")).contains("gzip");
        assertThat(packed.headers().allValues("Vary")).anyMatch(v -> v.toLowerCase().contains("accept-encoding"));
        assertThat(packed.body().length).isLessThan(plain.body().length / 2);
    }

    /** Свой код после релиза должен обновиться сразу, но без изменений отвечать пустым 304. */
    @Test
    void свойКодСверяетсяПоСодержимому() throws Exception {
        var first = get(OWN_CODE, "Accept-Encoding", "gzip");
        assertThat(first.headers().firstValue("Cache-Control").orElseThrow())
                .contains("no-cache").doesNotContain("no-store");
        assertThat(first.headers().firstValue("Content-Encoding")).contains("gzip");
        // Дата файла после отката релиза вводит браузер в заблуждение, поэтому её не отдаём.
        assertThat(first.headers().firstValue("Last-Modified")).isEmpty();
        String etag = first.headers().firstValue("ETag").orElseThrow();
        var same = get(OWN_CODE, "If-None-Match", etag);
        assertThat(same.statusCode()).isEqualTo(304);
        assertThat(same.body()).isEmpty();
        assertThat(get(OWN_CODE, "If-None-Match", "W/\"other\"").statusCode()).isEqualTo(200);
    }

    /** Ошибочный адрес не должен застрять в кеше браузера на год. */
    @Test
    void отсутствующийФайлНеКешируется() throws Exception {
        var missing = get("/assets/vendor/missing.js?v=1");
        assertThat(missing.statusCode()).isEqualTo(404);
        assertThat(missing.headers().firstValue("Cache-Control").orElse("")).doesNotContain("immutable");
    }
}
