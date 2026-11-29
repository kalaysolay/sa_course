package ru.analystgym.labs.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.time.Instant;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class ApplicationsSupervisorHttpTest {
    /** Даже локальный redirect не выполняется, исходный HTTP-статус доступен вызывающему. */
    @Test
    void honoursBoundDestinationWithoutFollowingRedirects() throws Exception {
        var server = server();
        var redirected = new AtomicInteger();
        server.createContext("/original", exchange -> {
            try (exchange) {
                exchange.getResponseHeaders().set("Location", "/redirected");
                exchange.sendResponseHeaders(302, -1);
            }
        });
        server.createContext("/redirected", exchange -> {
            try (exchange) {
                redirected.incrementAndGet();
                exchange.sendResponseHeaders(204, -1);
            }
        });
        server.start();
        try (var http = new ApplicationsSupervisorHttp()) {
            int port = server.getAddress().getPort();
            assertThat(http.send(ApplicationsSupervisorHttp.request(port, "/original").GET(),
                    Instant.now().plusSeconds(2), 128).statusCode()).isEqualTo(302);
            assertThat(redirected).hasValue(0);
            assertThatThrownBy(() -> ApplicationsSupervisorHttp.request(port, "https://example.net/"))
                    .isInstanceOf(IllegalArgumentException.class);
        } finally {
            server.stop(0);
        }
    }

    /** Граница проверяется и по Content-Length, и по фактическим входящим частям без длины. */
    @Test
    void boundsDeclaredAndChunkedResponseBytes() throws Exception {
        var server = server();
        for (String path : new String[] {"/fixed", "/stream"}) {
            server.createContext(path, exchange -> {
                try (exchange) {
                    exchange.sendResponseHeaders(200, path.equals("/fixed") ? 1024 : 0);
                    exchange.getResponseBody().write(new byte[1024]);
                }
            });
        }
        server.start();
        try (var http = new ApplicationsSupervisorHttp()) {
            for (String path : new String[] {"/fixed", "/stream"}) {
                assertThatThrownBy(() -> http.send(ApplicationsSupervisorHttp.request(server.getAddress().getPort(), path).GET(),
                        Instant.now().plusSeconds(2), 128))
                        .isInstanceOf(IOException.class)
                        .hasRootCauseMessage("Превышен предел ответа");
            }
        } finally {
            server.stop(0);
        }
    }

    /** Получение заголовков и первых байтов не продлевает общую границу чтения. */
    @Test
    void deadlineIncludesRemainingResponseBody() throws Exception {
        var server = server();
        var mayFinish = new CountDownLatch(1);
        var firstChunk = new CountDownLatch(1);
        try (var workers = Executors.newSingleThreadExecutor(); var http = new ApplicationsSupervisorHttp()) {
            server.setExecutor(workers);
            server.createContext("/wait", exchange -> {
                try (exchange) {
                    exchange.sendResponseHeaders(200, 0);
                    exchange.getResponseBody().write(1);
                    exchange.getResponseBody().flush();
                    firstChunk.countDown();
                    mayFinish.await(3, TimeUnit.SECONDS);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
            });
            server.start();
            try {
                assertThatThrownBy(() -> http.send(ApplicationsSupervisorHttp.request(server.getAddress().getPort(), "/wait").GET(),
                        Instant.now().plusMillis(800), 128))
                        .isInstanceOf(IOException.class)
                        .hasMessage("Бюджет HTTP-вызова истёк");
                assertThat(firstChunk.getCount()).isZero();
            } finally {
                mayFinish.countDown();
                server.stop(0);
            }
        }
    }

    private static HttpServer server() throws IOException {
        return HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 8);
    }
}
