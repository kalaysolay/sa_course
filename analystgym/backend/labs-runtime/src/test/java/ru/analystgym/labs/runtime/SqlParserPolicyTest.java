package ru.analystgym.labs.runtime;

import java.time.Duration;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static ru.analystgym.labs.runtime.SqlParserClient.Verdict.*;

/** Рассматривает только обычные учебные запросы и несовместимые с V1 формы. */
class SqlParserPolicyTest {
    private static final Set<String> RELATIONS = Set.of("applications", "clients");

    /** Типовые запросы должны распознаваться вместе с каждым вложенным выражением. */
    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT id, client FROM applications WHERE status = 'NEW' ORDER BY id;",
            "SELECT c.name, COUNT(a.id) AS n FROM clients c LEFT JOIN applications AS a ON a.client_id=c.id GROUP BY c.name HAVING COUNT(a.id)>1 ORDER BY n DESC",
            "SELECT c.id FROM clients c INNER JOIN applications a ON c.id=a.client_id",
            "SELECT c.id FROM clients c RIGHT OUTER JOIN applications a ON c.id=a.client_id",
            "SELECT c.id FROM clients c FULL JOIN applications a ON c.id=a.client_id",
            "SELECT c.id FROM clients c CROSS JOIN applications a",
            "SELECT id FROM applications WHERE client_id IN (SELECT id FROM clients WHERE name IS NOT NULL)",
            "SELECT a.id FROM applications a WHERE EXISTS (SELECT 1 FROM clients c WHERE c.id = a.client_id)",
            "SELECT x.id FROM (SELECT id FROM applications) AS x",
            "SELECT DISTINCT status FROM applications ORDER BY status LIMIT 2 OFFSET 1",
            "SELECT id FROM applications WHERE created_on >= DATE '2026-11-28'",
            "SELECT CASE WHEN status IS NULL THEN 'Не задан' ELSE UPPER(status) END AS label FROM applications",
            "SELECT CAST(amount AS numeric) * -2.5 AS total FROM applications",
            "SELECT COUNT(*) FROM applications WHERE confirmed = TRUE AND id BETWEEN 101 AND 103",
            "SELECT a.* FROM applications a WHERE client IN ('О''Рейли', 'Дина') OR client LIKE 'Мак%'",
            "WITH recent AS (SELECT id FROM applications), copied AS (SELECT id FROM recent) SELECT id FROM copied",
            "SELECT id FROM applications UNION ALL SELECT id FROM clients ORDER BY id",
            "SELECT COALESCE(status, 'NEW'), NULLIF(client, 'Дина') FROM applications"
    })
    void acceptsSupportedReadQueries(String sql) {
        assertThat(SqlParserPolicy.permits(sql, RELATIONS, 1024, 32)).as(sql).isTrue();
    }

    /** AST с неподдерживаемыми выражениями или исходными токенами за пределами обхода отклоняется целиком. */
    @ParameterizedTest
    @ValueSource(strings = {
            "UPDATE applications SET status='APPROVED' WHERE id=101",
            "SELECT id FROM inventory",
            "SELECT id FROM public.applications",
            "SELECT id FROM \"applications\"",
            "SELECT id FROM applications WHERE id IN (SELECT id FROM inventory)",
            "SELECT rank() OVER (ORDER BY id) FROM applications",
            "SELECT COUNT(*) FILTER (WHERE confirmed) FROM applications",
            "SELECT DISTINCT ON (status) id FROM applications",
            "SELECT id FROM applications FOR UPDATE",
            "SELECT id FROM applications; SELECT id FROM clients",
            "SELECT id FROM applications -- пояснение",
            "SELECT id FROM applications WHERE client LIKE 'A%' ESCAPE '!'",
            "SELECT id FROM applications FETCH FIRST 1 ROW ONLY"
    })
    void rejectsUnsupportedReadOrWriteForms(String sql) {
        assertThat(SqlParserPolicy.permits(sql, RELATIONS, 1024, 32)).as(sql).isFalse();
    }

    /** Оба результата получаются из дочерней JVM, а исчерпание deadline не позволяет запрос. */
    @Test
    void processReturnsOnlyBoundedVerdict() throws Exception {
        var helper = new SqlParserClient(Duration.ofSeconds(3), 16_384, 1024, 32);
        assertThat(helper.check("SELECT id FROM applications", RELATIONS)).isEqualTo(ALLOWED);
        assertThat(helper.check("SELECT id FROM inventory", RELATIONS)).isEqualTo(UNSUPPORTED);
        var late = new SqlParserClient(Duration.ofNanos(1), 16_384, 1024, 32);
        assertThat(late.check("SELECT id FROM applications", RELATIONS)).isEqualTo(TIMEOUT);
    }

    /** Проверяет ограничения байтов, токенов и глубины с короткими воспроизводимыми входами. */
    @Test
    void refusesQuotaExceededBeforeOrDuringTreeWalk() throws Exception {
        var helper = new SqlParserClient(Duration.ofSeconds(3), 16, 1024, 32);
        assertThat(helper.check("SELECT 'Текст'", Set.of())).isEqualTo(UNSUPPORTED);
        assertThat(SqlParserPolicy.permits("SELECT 1 + 2 + 3", Set.of(), 4, 32)).isFalse();
        assertThat(SqlParserPolicy.permits("SELECT (((1)))", Set.of(), 16, 2)).isFalse();
    }
}
