package ru.analystgym.labs;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.servlet.http.HttpServletResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.web.bind.annotation.*;

/** Служебная граница для локального рантайма. По умолчанию маршруты не зарегистрированы. */
@Configuration
@ConditionalOnProperty(prefix = "labs.control", name = "local-enabled", havingValue = "true")
public class LocalLabControl {
    /** Служебные запросы принимаются только с loopback и с отдельным секретом деплоя. */
    @Bean
    @Order(0)
    SecurityFilterChain localLabSecurity(HttpSecurity http, @Value("${labs.control.secret}") String secret) throws Exception {
        if (secret.length() < 32) throw new IllegalStateException("Для локального надзора нужен отдельный секрет");
        byte[] expected = ("Bearer " + secret).getBytes(StandardCharsets.UTF_8);
        return http.securityMatcher("/internal/labs/**")
                .csrf(csrf -> csrf.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .addFilterBefore((request, response, chain) -> {
                    var httpRequest = (jakarta.servlet.http.HttpServletRequest) request;
                    var address = httpRequest.getRemoteAddr();
                    var headers = java.util.Collections.list(httpRequest.getHeaders("Authorization"));
                    boolean local = address.equals("127.0.0.1") || address.equals("::1") || address.equals("0:0:0:0:0:0:0:1");
                    if (!local || headers.size() != 1 || !MessageDigest.isEqual(expected,
                            headers.getFirst().getBytes(StandardCharsets.UTF_8))) {
                        ((HttpServletResponse) response).setStatus(404);
                        return;
                    }
                    chain.doFilter(request, response);
                }, AuthorizationFilter.class)
                .authorizeHttpRequests(routes -> routes.anyRequest().permitAll()).build();
    }

    /** Локальный управляющий протокол. Browser route не проксирует его данные. */
    @RestController
    @RequestMapping("/internal/labs/{kind}")
    @ConditionalOnProperty(prefix = "labs.control", name = "local-enabled", havingValue = "true")
    public static class Controller {
        private final LabCoordinator coordinator;
        private final int cancelEarlyMs;

        public Controller(LabCoordinator coordinator, @Value("${labs.control.cancel-early-ms:1000}") int cancelEarlyMs) {
            if (cancelEarlyMs < 1) throw new IllegalArgumentException("Бюджет остановки должен быть положительным");
            this.coordinator = coordinator;
            this.cancelEarlyMs = cancelEarlyMs;
        }

        /** Состояние, сообщённое отдельным supervisor. */
        public record Heartbeat(long resourceEpoch, boolean online) { }
        /** Принятый ранее lease и результат доверенного исполнителя. */
        public record Outcome(LabCoordinator.Lease lease, boolean success, JsonNode result) { }

        /** Обновляет готовность только текущего поколения среды. */
        @PostMapping("/heartbeat")
        public ResponseEntity<?> heartbeat(@PathVariable LabSettings.Kind kind, @RequestBody Heartbeat pulse) {
            return privateView(Map.of("accepted", coordinator.heartbeat(kind, pulse.resourceEpoch(), pulse.online())));
        }

        /** Выдаёт работу доверенному рантайму с неизменяемым deadline. */
        @PostMapping("/claim")
        public ResponseEntity<?> claim(@PathVariable LabSettings.Kind kind, @RequestParam long resourceEpoch) {
            return coordinator.claim(kind, resourceEpoch).<ResponseEntity<?>>map(Controller::privateView)
                    .orElseGet(() -> ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build());
        }

        /** Продлевает владение lease внутри фиксированного времени исполнения. */
        @PostMapping("/renew")
        public ResponseEntity<?> renew(@PathVariable LabSettings.Kind kind, @RequestBody LabCoordinator.Lease lease) {
            return privateView(Map.of("accepted", coordinator.renew(kind, lease)));
        }

        /** Принимает фактически полученный результат операции. */
        @PostMapping("/finish")
        public ResponseEntity<?> finish(@PathVariable LabSettings.Kind kind, @RequestBody Outcome outcome) {
            return privateView(Map.of("accepted", coordinator.finish(kind, outcome.lease(), outcome.success(), outcome.result())));
        }

        /** Возвращает запросы, требующие независимого подтверждения остановки. */
        @PostMapping("/stops")
        public ResponseEntity<?> stops(@PathVariable LabSettings.Kind kind, @RequestParam long resourceEpoch) {
            return privateView(coordinator.dueStops(kind, resourceEpoch, cancelEarlyMs));
        }

        /** Получает подтверждение остановки конкретного job от supervisor. */
        @PostMapping("/stopped")
        public ResponseEntity<?> stopped(@PathVariable LabSettings.Kind kind, @RequestBody LabCoordinator.Stop stop) {
            return privateView(Map.of("accepted", coordinator.confirmStopped(kind, stop)));
        }

        /** Немедленно прекращает допуск к отказавшему ресурсу. */
        @PostMapping("/invalidate")
        public ResponseEntity<?> invalidate(@PathVariable LabSettings.Kind kind, @RequestParam long resourceEpoch) {
            return privateView(Map.of("accepted", coordinator.invalidate(kind, resourceEpoch)));
        }

        /** Фиксирует подтверждённую остановку поколения целиком. */
        @PostMapping("/resource-stopped")
        public ResponseEntity<?> resourceStopped(@PathVariable LabSettings.Kind kind, @RequestParam long resourceEpoch) {
            return privateView(Map.of("resourceEpoch", coordinator.confirmResourceStopped(kind, resourceEpoch)));
        }

        private static <T> ResponseEntity<T> privateView(T value) {
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(value);
        }
    }
}
