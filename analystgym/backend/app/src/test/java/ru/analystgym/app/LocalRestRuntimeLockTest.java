package ru.analystgym.app;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import java.io.IOException;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Проверяет исключительное владение локальной БД, включая разные записи одного адреса. */
class LocalRestRuntimeLockTest {
    /** Вторая копия приложения не должна сбрасывать поколение первой, даже до первого heartbeat. */
    @Test
    void исключаетВторогоВладельцаИОсвобождаетсяПослеОстановки() throws Exception {
        String database = "rest_lock_" + UUID.randomUUID();
        String url = "jdbc:postgresql://localhost/" + database;
        try (var first = LocalRestRuntimeLock.acquire(url)) {
            assertThatThrownBy(() -> LocalRestRuntimeLock.acquire("jdbc:postgresql://127.0.0.1:5432/" + database))
                    .isInstanceOf(IOException.class).hasMessageContaining("уже запущен");
            assertThatThrownBy(() -> LocalRestRuntimeLock.acquire("jdbc:postgresql://[::1]:5432/" + database))
                    .isInstanceOf(IOException.class).hasMessageContaining("уже запущен");
        }
        try (var next = LocalRestRuntimeLock.acquire(url)) { /* Блокировка действительно освобождена. */ }
    }

    /** Автоматический сброс разрешён только на одном локальном хосте; секретный URL не попадает в ошибку. */
    @Test
    void запрещаетУдалённуюБазуИБезопасноОбрабатываетРеквизиты() {
        for (String url : java.util.List.of("jdbc:postgresql://db/analystgym",
                "jdbc:postgresql://user:private-password@localhost/analystgym", "broken private-password")) {
            assertThatThrownBy(() -> LocalRestRuntimeLock.acquire(url)).isInstanceOf(IOException.class)
                    .hasMessageContaining("только для локальной PostgreSQL").hasMessageNotContaining("private-password");
        }
    }
}
