package ru.analystgym.assessment.service;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Диагностика должна измерять знания, а не умение выбирать самый длинный вариант.
 * Раньше эта стратегия давала почти 100 баллов без чтения вопросов; тест не даёт
 * такому банку вернуться. Проверяем банк макета и его паритет с миграцией V35.
 */
class AssessmentBankQualityTest {

    /** Банк может меняться вместе с новой миграцией: тогда здесь меняется её имя. */
    private static final String MIGRATION = "/db/migration/V35__assessment_balanced_options.sql";
    private static final Path MOCKUP = Path.of("../../../tasks-mockup/assets/js/questions.js");
    private static final double MAX_STRATEGY_SHARE = 0.35;
    private static final double MAX_LENGTH_RATIO = 1.35;
    /** Для кратких терминов отношение длин бессмысленно (PUT и CONNECT), там важна разница. */
    private static final int SHORT_OPTION = 25;
    private static final int SHORT_OPTION_DIFF = 12;

    /** Литералы JS (ключи без кавычек, одинарные кавычки, комментарии) Jackson читает сам. */
    private static List<JsonNode> mockupBank() throws Exception {
        String js = Files.readString(MOCKUP);
        ObjectMapper lenient = new ObjectMapper()
                .configure(JsonParser.Feature.ALLOW_UNQUOTED_FIELD_NAMES, true)
                .configure(JsonParser.Feature.ALLOW_SINGLE_QUOTES, true)
                .configure(JsonParser.Feature.ALLOW_COMMENTS, true);
        List<JsonNode> bank = new ArrayList<>();
        // Банк собран из двух массивов: основного и добавленного через concat.
        var arrays = Pattern.compile("SA_DATA\\.questions = (?:SA_DATA\\.questions\\.concat\\()?(\\[.*?\\n])", Pattern.DOTALL).matcher(js);
        while (arrays.find()) lenient.readTree(arrays.group(1)).forEach(bank::add);
        return bank;
    }

    private static List<Integer> lengths(JsonNode question) {
        List<Integer> result = new ArrayList<>();
        question.path("options").forEach(option -> result.add(option.asText().length()));
        return result;
    }

    private static int answerLength(JsonNode question) {
        return lengths(question).get(question.path("answer").asInt());
    }

    private static void assertStrategyIsWeak(String name, List<JsonNode> bank, Predicate<JsonNode> wins) {
        double share = (double) bank.stream().filter(wins).count() / bank.size();
        assertThat(share).as("Доля верных у стратегии «%s»", name).isLessThanOrEqualTo(MAX_STRATEGY_SHARE);
    }

    @Test
    void длинаВариантовНеВыдаётВерныйОтвет() throws Exception {
        // given: весь банк (55 вопросов: сбой разбора не должен дать ложный успех);
        List<JsonNode> bank = mockupBank();
        assertThat(bank).hasSize(55);

        // then: в каждом вопросе варианты сопоставимы по длине.
        for (JsonNode question : bank) {
            var sizes = lengths(question).stream().mapToInt(Integer::intValue).summaryStatistics();
            boolean shortTerms = sizes.getMax() <= SHORT_OPTION
                    && sizes.getMax() - sizes.getMin() <= SHORT_OPTION_DIFF;
            assertThat(shortTerms || sizes.getMax() <= sizes.getMin() * MAX_LENGTH_RATIO)
                    .as("%s: длины вариантов %s", question.path("id").asText(), lengths(question)).isTrue();
        }
    }

    @Test
    void механическиеСтратегииНеПроходятТест() throws Exception {
        // given: банк; ничью по длине засчитываем стратегии как успех — это худший для нас случай.
        List<JsonNode> bank = mockupBank();

        // then: ни длина, ни место варианта не дают больше трети верных ответов.
        assertStrategyIsWeak("самый длинный", bank,
                q -> answerLength(q) == lengths(q).stream().mapToInt(i -> i).max().orElseThrow());
        assertStrategyIsWeak("самый короткий", bank,
                q -> answerLength(q) == lengths(q).stream().mapToInt(i -> i).min().orElseThrow());
        for (int position = 0; position < 4; position++) {
            int fixed = position;
            assertStrategyIsWeak("позиция " + (position + 1), bank, q -> q.path("answer").asInt() == fixed);
        }
    }

    @Test
    void миграцияИМакетСодержатОдинБанк() throws Exception {
        // given: JSON, которым миграция обновляет таблицу вопросов, и банк макета;
        String sql;
        try (var stream = getClass().getResourceAsStream(MIGRATION)) {
            sql = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
        JsonNode migrated = new ObjectMapper().readTree(sql.split(Pattern.quote("$bank$"))[1]);
        List<JsonNode> bank = mockupBank();

        // then: тексты, варианты, ответы и разборы совпадают, иначе пороги выше
        // проверяли бы не тот банк, который видит человек на сервере.
        assertThat(migrated).hasSameSizeAs(bank);
        for (int i = 0; i < bank.size(); i++) {
            for (String field : List.of("id", "question", "options", "answer", "explain")) {
                assertThat(migrated.get(i).path(field)).as("%s.%s", bank.get(i).path("id").asText(), field)
                        .isEqualTo(bank.get(i).path(field));
            }
        }
    }
}
