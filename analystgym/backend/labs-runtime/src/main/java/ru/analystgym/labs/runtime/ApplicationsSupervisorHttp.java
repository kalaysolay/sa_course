package ru.analystgym.labs.runtime;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** HTTP-транспорт замкнут на loopback, общий deadline включает чтение тела. */
final class ApplicationsSupervisorHttp implements AutoCloseable {
    private final HttpClient client = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .followRedirects(HttpClient.Redirect.NEVER)
            .proxy(ProxySelector.of(null))
            .connectTimeout(Duration.ofSeconds(1))
            .build();

    static HttpRequest.Builder request(int port, String target) {
        if (port < 1 || port > 65535 || !target.startsWith("/") || target.startsWith("//")) {
            throw new IllegalArgumentException("Ожидается локальный маршрут среды");
        }
        URI uri = URI.create("http://127.0.0.1:" + port + target);
        if (uri.getFragment() != null || !"127.0.0.1".equals(uri.getHost()) || uri.getPort() != port) {
            throw new IllegalArgumentException("Ожидается локальный маршрут среды");
        }
        return HttpRequest.newBuilder(uri);
    }

    HttpResponse<byte[]> send(HttpRequest.Builder request, Instant deadline, int maxBytes)
            throws IOException, InterruptedException {
        long millis = Duration.between(Instant.now(), deadline).toMillis();
        if (millis < 1) {
            throw new IOException("Бюджет HTTP-вызова истёк");
        }
        var future = client.sendAsync(request.timeout(Duration.ofMillis(millis)).build(),
                info -> new BoundedBody(maxBytes, info.headers().firstValueAsLong("Content-Length").orElse(0)));
        try {
            return future.get(millis, TimeUnit.MILLISECONDS);
        } catch (ExecutionException ex) {
            throw new IOException("Локальный HTTP-вызов не завершён", ex.getCause());
        } catch (TimeoutException | InterruptedException ex) {
            future.cancel(true);
            if (ex instanceof InterruptedException interrupted) throw interrupted;
            throw new IOException("Бюджет HTTP-вызова истёк", ex);
        }
    }

    @Override
    public void close() {
        client.shutdownNow();
    }

    private static final class BoundedBody implements HttpResponse.BodySubscriber<byte[]> {
        private final CompletableFuture<byte[]> result = new CompletableFuture<>();
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        private final int limit;
        private final long declared;
        private Flow.Subscription subscription;

        BoundedBody(int limit, long declared) {
            this.limit = limit;
            this.declared = declared;
        }

        @Override
        public CompletableFuture<byte[]> getBody() { return result; }

        @Override
        public void onSubscribe(Flow.Subscription subscription) {
            this.subscription = subscription;
            if (declared > limit) {
                reject();
            } else {
                subscription.request(1);
            }
        }

        @Override
        public void onNext(List<ByteBuffer> chunks) {
            for (var chunk : chunks) {
                if (chunk.remaining() > limit - bytes.size()) {
                    reject();
                    return;
                }
                byte[] part = new byte[chunk.remaining()];
                chunk.get(part);
                bytes.writeBytes(part);
            }
            subscription.request(1);
        }

        @Override
        public void onError(Throwable error) { result.completeExceptionally(error); }

        @Override
        public void onComplete() { result.complete(bytes.toByteArray()); }

        private void reject() {
            subscription.cancel();
            result.completeExceptionally(new IOException("Превышен предел ответа"));
        }
    }
}
