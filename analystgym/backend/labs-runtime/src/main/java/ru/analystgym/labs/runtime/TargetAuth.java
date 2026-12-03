package ru.analystgym.labs.runtime;

import com.sun.net.httpserver.Headers;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Отдельно проверяет подпись операции и учётные данные учебного API. */
final class TargetAuth {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Set<String> TOKEN_FIELDS = Set.of("grant_type", "client_id", "client_secret", "scope");
    private final UUID session;
    private final int epoch;
    private final String controlSecret;
    private final long maxDeadlineMs;
    private final String scheme;
    private final String readToken = random();
    private final String writeToken = random();
    private final String username = "learner";
    private final String password = random();
    private final String apiKey = random();

    record Operation(UUID id, long deadline, AtomicBoolean cancelled) {
        void requireActive() {
            if (cancelled.get() || deadline <= System.currentTimeMillis()) {
                throw TargetProblem.context(408, "context_deadline");
            }
        }
    }

    record Credentials(String mode, String readToken, String writeToken, String username, String password, String apiKey) { }

    TargetAuth(UUID session, int epoch, String controlSecret, long maxDeadlineMs, String scheme) {
        this.session = session;
        this.epoch = epoch;
        this.controlSecret = controlSecret;
        this.maxDeadlineMs = maxDeadlineMs;
        this.scheme = scheme;
    }

    boolean control(Headers headers) {
        return matches(controlSecret, single(headers, "X-Lab-Control"));
    }

    Operation operation(Headers headers, String method, String target) {
        String rawId = single(headers, "X-Lab-Operation-Id");
        String rawSession = single(headers, "X-Lab-Session-Id");
        String rawEpoch = single(headers, "X-Lab-Epoch");
        String rawDeadline = single(headers, "X-Lab-Deadline");
        String received = single(headers, "X-Lab-Signature");
        if (!session.toString().equals(rawSession) || !Integer.toString(epoch).equals(rawEpoch)
                || rawId == null || rawDeadline == null || received == null
                || !matches(signature(controlSecret, method, target, rawId, rawSession, rawEpoch, rawDeadline), received)) {
            throw TargetProblem.context(403, "context_invalid");
        }
        try {
            UUID id = UUID.fromString(rawId);
            long deadline = Long.parseLong(rawDeadline);
            if (!id.toString().equals(rawId) || !Long.toString(deadline).equals(rawDeadline)
                    || deadline > System.currentTimeMillis() + maxDeadlineMs) {
                throw TargetProblem.context(403, "context_invalid");
            }
            var operation = new Operation(id, deadline, new AtomicBoolean());
            operation.requireActive();
            return operation;
        } catch (IllegalArgumentException ex) {
            throw TargetProblem.context(403, "context_invalid");
        }
    }

    void verifyTraining(Headers headers, boolean writes) {
        if (scheme.equals("none")) {
            return;
        }
        String authorization = single(headers, "Authorization");
        String suppliedKey = single(headers, "X-API-Key");
        switch (scheme) {
            case "bearer" -> {
                String token = extract(authorization, "Bearer");
                if (matches(readToken, token)) {
                    if (writes) {
                        throw new TargetProblem(403, "insufficient_scope", "Нужен учебный токен с правом записи");
                    }
                } else if (!matches(writeToken, token)) {
                    throw TargetProblem.unauthorized("Bearer realm=\"applications\"");
                }
            }
            case "basic" -> {
                String expected = Base64.getEncoder().encodeToString((username + ":" + password).getBytes(StandardCharsets.UTF_8));
                if (!matches(expected, extract(authorization, "Basic"))) {
                    throw TargetProblem.unauthorized("Basic realm=\"applications\", charset=\"UTF-8\"");
                }
            }
            case "api_key" -> {
                if (!matches(apiKey, suppliedKey)) {
                    throw TargetProblem.unauthorized("ApiKey realm=\"applications\", name=\"X-API-Key\"");
                }
            }
            default -> throw new IllegalStateException("Неподдерживаемая схема учебной авторизации");
        }
    }

    Credentials credentials() {
        return new Credentials(scheme, scheme.equals("bearer") ? readToken : null, scheme.equals("bearer") ? writeToken : null,
                scheme.equals("basic") ? username : null, scheme.equals("basic") ? password : null,
                scheme.equals("api_key") ? apiKey : null);
    }

    /** Выдаёт настоящий токен текущей среды для учебного client_credentials grant. */
    Map<String, String> token(Map<String, String> form) {
        if (!scheme.equals("bearer")) throw TargetProblem.missing();
        if (!TOKEN_FIELDS.containsAll(form.keySet())
                || !form.containsKey("grant_type")) {
            throw new TargetProblem(400, "invalid_request", "Укажите grant_type, client_id, client_secret и необязательный scope");
        }
        if (!"client_credentials".equals(form.get("grant_type"))) {
            throw new TargetProblem(400, "unsupported_grant_type", "Поддерживается client_credentials");
        }
        // Это открытые реквизиты учебного клиента, а не секреты платформы. Токены случайны и изолированы по средам.
        if (!matches("demo-client", form.get("client_id")) || !matches("demo-secret", form.get("client_secret"))) {
            throw new TargetProblem(400, "invalid_client", "Неверные реквизиты учебного клиента");
        }
        String scope = form.getOrDefault("scope", "read");
        if (!scope.equals("read") && !scope.equals("read write")) {
            throw new TargetProblem(400, "invalid_scope", "Доступны scope read или read write");
        }
        return Map.of("access_token", scope.equals("read") ? readToken : writeToken, "token_type", "Bearer", "scope", scope);
    }


    static String single(Headers headers, String name) {
        List<String> values = headers.get(name);
        return values != null && values.size() == 1 ? values.getFirst() : null;
    }

    static String signature(String secret, String method, String target, String id, String session, String epoch, String deadline) {
        String text = String.join("\n", "applications-v1", method, target, id, session, epoch, deadline);
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(text.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Подпись учебного вызова недоступна", ex);
        }
    }

    private static String extract(String value, String expectedScheme) {
        String prefix = expectedScheme + " ";
        return value != null && value.regionMatches(true, 0, prefix, 0, prefix.length()) ? value.substring(prefix.length()) : null;
    }

    private static boolean matches(String expected, String received) {
        return received != null && MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                received.getBytes(StandardCharsets.UTF_8));
    }

    private static String random() {
        byte[] bytes = new byte[24];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
