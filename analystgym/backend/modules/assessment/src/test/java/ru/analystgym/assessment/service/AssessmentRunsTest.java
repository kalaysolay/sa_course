package ru.analystgym.assessment.service;

import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Правила прохождения, которые не зависят от базы: порядок вариантов и минимальное время. */
class AssessmentRunsTest {

    @Test
    void перемешиваниеСохраняетВерныйОтветПоТексту() {
        // given: вопрос, где верен «в»;
        var source = new AssessmentResult.QuestionInput("q1", "data", 2, "Вопрос",
                List.of("а", "б", "в", "г"), 2, "Разбор");
        Set<Integer> positions = new HashSet<>();
        var random = new Random(42);

        for (int i = 0; i < 200; i++) {
            // when: перемешиваем;
            var mixed = AssessmentRuns.shuffled(source, random);
            // then: состав прежний, номер указывает на тот же текст — иначе
            // человек получил бы ошибку за верный ответ.
            assertThat(mixed.options()).containsExactlyInAnyOrderElementsOf(source.options());
            assertThat(mixed.options().get(mixed.answer())).isEqualTo("в");
            assertThat(mixed.id()).isEqualTo("q1");
            assertThat(mixed.explain()).isEqualTo("Разбор");
            positions.add(mixed.answer());
        }
        // Верный ответ бывает на каждом месте: стратегия «всегда B» не работает.
        assertThat(positions).containsExactlyInAnyOrder(0, 1, 2, 3);
    }

    @Test
    void минимальноеВремяЗависитОтЧислаОтветов() {
        Instant started = Instant.parse("2026-01-01T00:00:00Z");

        // 55 ответов по 6 секунд — 330 секунд; через 2 минуты осталось ещё 210.
        assertThat(AssessmentRuns.retryAfterSec(started, started.plusSeconds(120), 55, 6)).isEqualTo(210);
        // Остаток округляем вверх: повтор ровно через названное время обязан пройти.
        assertThat(AssessmentRuns.retryAfterSec(started, started.plusMillis(5_500), 1, 6)).isEqualTo(1);
        // Граница: ровно минимальное время уже достаточно.
        assertThat(AssessmentRuns.retryAfterSec(started, started.plusSeconds(330), 55, 6)).isZero();
        // Пустое прохождение и отключённая проверка никого не задерживают.
        assertThat(AssessmentRuns.retryAfterSec(started, started, 0, 6)).isZero();
        assertThat(AssessmentRuns.retryAfterSec(started, started, 55, 0)).isZero();
    }

    @Test
    void отрицательныйПорогОстанавливаетЗапуск() {
        // Опечатка в env должна быть видна при старте, а не молча отключать проверку.
        assertThatThrownBy(() -> new AssessmentRuns(null, null, null, null, 7, -1))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("отрицательным");
    }
}
