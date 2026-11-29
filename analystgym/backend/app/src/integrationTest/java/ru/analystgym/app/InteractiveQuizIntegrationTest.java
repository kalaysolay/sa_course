package ru.analystgym.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.analystgym.courses.LearningProgressProjector;
import ru.analystgym.labs.QuizHistoryRetention;
import ru.analystgym.identity.security.Roles;

import static org.assertj.core.api.Assertions.assertThat;

/** Тренировочный тест и его прогресс через HTTP, закреплённый релиз и настоящую PostgreSQL. */
@Testcontainers
@TestPropertySource(properties = {
        "content.lessons.completion-poll-ms=3600000", "content.lessons.completion-initial-delay-ms=3600000"
})
class InteractiveQuizIntegrationTest extends InteractiveLessonHttpTest {
    private static final String ACTIVITIES = "/api/admin/activities";
    private static final String RUNS = "/api/learning/runs/";
    private static final String EXPLANATION = "Скрытое пояснение к ответу";

    @Container
    static final PostgreSQLContainer<?> DB = new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", DB::getJdbcUrl);
        properties.add("spring.datasource.username", DB::getUsername);
        properties.add("spring.datasource.password", DB::getPassword);
    }

    @Autowired JdbcClient db;
    @Autowired LearningProgressProjector projector;
    @Autowired QuizHistoryRetention retention;

    /** До Check нет ответов, 2 из 3 не дают 67%, а подтверждённый зачёт переживает повтор доставки. */
    @Test
    void quizKeepsAnswersPrivateAndProjectsConfirmedOutcomeOnce() throws Exception {
        var setup = publishQuiz();
        var usage = get(setup.author(), ACTIVITIES + "/" + setup.activity() + "/usages").get(0);
        assertThat(text(usage, "lessonId")).isEqualTo(setup.lesson());
        assertThat(text(usage, "placementId")).isEqualTo(setup.placement());
        var account = account();
        var student = login(account.email());
        var anonymous = get(null, PUBLIC + "/" + setup.course() + "/preview-lessons/" + setup.lesson());
        assertSafeQuiz(anonymous);
        var run = create(student, PUBLIC + "/" + setup.course() + "/enrollments", Map.of());
        String runId = text(run, "id");
        assertThat(text(run, "releaseId")).isEqualTo(setup.release());
        String lessonPath = RUNS + runId + "/lessons/" + setup.lesson();
        String block = blockPath(runId, setup.placement());
        assertSafeQuiz(get(student, lessonPath));

        var ack = put(student, lessonPath + "/read", Map.of("readAcknowledged", true));
        assertThat(ack.path("readAcknowledged").asBoolean()).isTrue();
        assertThat(ack.path("completed").asBoolean()).isFalse();

        var wrong = setup.answers(false, false);
        var incomplete = Map.of("answers", List.of(setup.question().answer(List.of(setup.question().correct()))));
        expect(request("POST", block + "/checks", student, incomplete, newKey(), true), 400);
        var saved = put(student, block + "/draft", Map.of("expectedVersion", 0, "payload", wrong));
        var otherDevice = login(account.email());
        assertThat(get(otherDevice, block + "/draft").path("payload")).isEqualTo(json.valueToTree(wrong));
        expect(request("PUT", block + "/draft", otherDevice,
                Map.of("expectedVersion", 0, "payload", wrong), null, true), 409);
        assertThat(version(saved)).isOne();

        var incorrect = submit(student, block, wrong, newKey());
        assertThat(text(incorrect, "outcome")).isEqualTo("incorrect");
        assertThat(incorrect.at("/result/correctQuestions").asInt()).isEqualTo(2);
        assertThat(incorrect.at("/result/totalQuestions").asInt()).isEqualTo(3);
        assertThat(incorrect.at("/result/passingPercent").asInt()).isEqualTo(67);
        assertThat(incorrect.at("/result/percent").asText()).isEqualTo("66.67");

        var passedAnswers = setup.answers(false, true);
        String key = newKey();
        expect(request("POST", block + "/checks", student, passedAnswers, key, false), 403);
        var passed = submit(student, block, passedAnswers, key);
        String checkId = text(passed, "id");
        assertThat(text(passed, "outcome")).isEqualTo("passed");
        assertThat(passed.at("/result/feedback/0/explanation").asText()).isEqualTo(EXPLANATION);
        assertThat(passed.at("/result/feedback/0/correctOptionIds/0").asText()).isEqualTo(setup.question().correct());
        assertThat(text(submit(otherDevice, block, passedAnswers, key), "id")).isEqualTo(checkId);
        var outsider = login(account().email());
        expect(request("GET", "/api/learning/checks/" + checkId, outsider, null, null, false), 404);
        expect(request("POST", block + "/checks", outsider, passedAnswers, newKey(), true), 404);

        UUID checkUuid = UUID.fromString(checkId);
        assertThat(db.sql("""
                SELECT count(*) FROM learning_completion_outbox o JOIN learning_activity_checks c ON c.id=o.check_id
                WHERE c.id=? AND c.outcome='passed' AND o.delivered_at IS NULL
                """).param(checkUuid).query(Long.class).single()).isOne();
        assertThat(get(student, lessonPath).path("completed").asBoolean()).isFalse();

        projector.drain();
        assertThat(get(student, lessonPath).path("completed").asBoolean()).isTrue();
        String firstPassed = firstPassedAt(runId, setup.placement());
        db.sql("UPDATE learning_completion_outbox SET delivered_at=NULL WHERE check_id=?").param(checkUuid).update();
        projector.drain();
        assertThat(db.sql("SELECT count(*) FROM learning_completion_inbox WHERE check_id=?")
                .param(checkUuid).query(Long.class).single()).isOne();
        assertThat(firstPassedAt(runId, setup.placement())).isEqualTo(firstPassed);

        submit(student, block, wrong, newKey());
        projector.drain();
        var progress = get(student, lessonPath);
        assertThat(progress.path("completed").asBoolean()).isTrue();
        assertThat(progress.at("/placements/0/passed").asBoolean()).isTrue();
        assertThat(progress.at("/placements/0/lastOutcome").asText()).isEqualTo("incorrect");
        assertThat(firstPassedAt(runId, setup.placement())).isEqualTo(firstPassed);
    }

    /** Истечение срока ограничивает детали и оставляет зачёт и квитанцию повторной команды. */
    @Test
    void expiresQuizDetailsWithoutReplayingCheckOrRevokingProgress() throws Exception {
        var setup = publishQuiz();
        var owner = login(account().email());
        String run = text(create(owner, PUBLIC + "/" + setup.course() + "/enrollments", Map.of()), "id");
        String lesson = RUNS + run + "/lessons/" + setup.lesson();
        String block = blockPath(run, setup.placement());
        put(owner, lesson + "/read", Map.of("readAcknowledged", true));

        var answers = setup.answers(false, true);
        String key = newKey();
        var passed = submit(owner, block, answers, key);
        UUID check = UUID.fromString(text(passed, "id"));
        projector.drain();
        assertThat(passed.path("detailsAvailableUntil").isTextual()).isTrue();
        db.sql("UPDATE learning_activity_checks SET created_at=now()-interval '181 days' WHERE id=?").param(check).update();

        expect(request("GET", "/api/learning/checks/" + check, owner, null, null, false), 410);
        retention.purge();
        assertThat(db.sql("SELECT submitted IS NULL AND result IS NULL FROM learning_activity_checks WHERE id=?")
                .param(check).query(Boolean.class).single()).isTrue();
        var repeated = submit(owner, block, answers, key);
        assertThat(text(repeated, "id")).isEqualTo(check.toString());
        assertThat(text(repeated, "outcome")).isEqualTo("passed");
        assertThat(repeated.path("result").isNull()).isTrue();
        expect(request("POST", block + "/checks", owner, setup.answers(false, false), key, true), 409);
        assertThat(get(owner, block + "/checks").size()).isOne();
        assertThat(get(owner, lesson).path("completed").asBoolean()).isTrue();
        assertThat(db.sql("SELECT response::text FROM lesson_command_receipts WHERE command_key=?")
                .param(UUID.fromString(key)).query(String.class).single()).doesNotContain("feedback", "answers");
    }

    /** Новая редакция задания и waiver действуют только в том релизе, к которому они привязаны. */
    @Test
    void releasePinsQuizAndRepeatStartsIndependentRun() throws Exception {
        var setup = publishQuiz();
        var owner = login(account().email());
        String enrollments = PUBLIC + "/" + setup.course() + "/enrollments";
        var original = create(owner, enrollments, Map.of());
        String originalId = text(original, "id");
        String originalLesson = RUNS + originalId + "/lessons/" + setup.lesson();
        String originalBlock = blockPath(originalId, setup.placement());
        put(owner, originalLesson + "/read", Map.of("readAcknowledged", true));

        String activity = ACTIVITIES + "/" + setup.activity();
        var activityDraft = get(setup.author(), activity + "/draft");
        var nextActivityDraft = put(setup.author(), activity + "/draft", Map.of(
                "expectedVersion", version(activityDraft), "authorConfig", setup.config(true)));
        var nextRevision = create(setup.author(), activity + "/revisions", Map.of("expectedVersion", version(nextActivityDraft)));
        String coursePath = ADMIN + "/" + setup.course();
        assertThat(version(get(setup.author(), coursePath + "/draft"))).isEqualTo(setup.draftVersion());
        int newVersion = saveQuizDocument(setup.author(), coursePath, setup.lesson(), setup.placement(),
                text(nextRevision, "id"), setup.draftVersion());
        var newRelease = publish(setup.author(), coursePath, newVersion);
        assertThat(newRelease).isNotEqualTo(setup.release());

        assertThat(text(create(owner, enrollments, Map.of()), "id")).isEqualTo(originalId);
        var newStudent = login(account().email());
        var newRun = create(newStudent, enrollments, Map.of());
        String newerId = text(newRun, "id");
        assertThat(text(newRun, "releaseId")).isEqualTo(newRelease);
        assertThat(text(submit(owner, originalBlock, setup.answers(false, true), newKey()), "outcome")).isEqualTo("passed");
        assertThat(text(submit(newStudent, blockPath(newerId, setup.placement()),
                setup.answers(false, true), newKey()), "outcome")).isEqualTo("incorrect");

        String newerLesson = RUNS + newerId + "/lessons/" + setup.lesson();
        put(newStudent, newerLesson + "/read", Map.of("readAcknowledged", true));
        create(setup.author(), "/api/admin/releases/" + newRelease + "/waivers",
                Map.of("placementId", setup.placement(), "reason", "Дефект задания в новой редакции"));
        assertThat(get(newStudent, newerLesson).path("completed").asBoolean()).isTrue();
        assertThat(get(newStudent, newerLesson).at("/placements/0/waived").asBoolean()).isTrue();
        assertThat(get(owner, originalLesson).at("/placements/0/waived").asBoolean()).isFalse();

        var repeated = create(owner, RUNS + originalId + "/repeat", Map.of("expectedRunVersion", version(original)));
        assertThat(text(repeated, "id")).isNotIn(originalId, newerId);
        assertThat(text(repeated, "releaseId")).isEqualTo(newRelease);
        assertThat(repeated.path("sequence").asInt()).isEqualTo(2);
        assertThat(get(owner, RUNS + text(repeated, "id") + "/lessons/" + setup.lesson())
                .path("readAcknowledged").asBoolean()).isFalse();
        projector.drain();
        assertThat(get(owner, originalLesson).path("completed").asBoolean()).isTrue();

        int currentVersion = version(get(setup.author(), coursePath + "/draft"));
        expect(request("POST", coursePath + "/archive", setup.author(), Map.of("expectedVersion", currentVersion),
                newKey(), true), 200);
        expect(request("GET", PUBLIC + "/" + setup.course(), null, null, null, false), 404);
        assertThat(text(create(owner, enrollments, Map.of()), "id")).isEqualTo(text(repeated, "id"));
        expect(request("POST", "/api/admin/releases/" + newRelease + "/withdraw", setup.author(),
                Map.of("reason", "Техническая проблема в новой редакции"), newKey(), true), 200);
        expect(request("GET", newerLesson, newStudent, null, null, false), 410);
        assertThat(get(owner, originalLesson).path("completed").asBoolean()).isTrue();
    }

    private PublishedQuiz publishQuiz() throws Exception {
        var editor = account();
        setRole(editor, Roles.METHODIST);
        var author = login(editor.email());
        var course = createCourse(author);
        String id = text(course, "id");
        String path = ADMIN + "/" + id;
        var module = createModule(author, path, version(course), "Программа с тестом", 0);
        var lesson = createLesson(author, path, module.version(), module.id(), true, 0);
        var first = Question.create();
        var multiple = Question.create();
        var last = Question.create();
        var draft = create(author, ACTIVITIES, Map.of("kind", "quiz", "authorConfig", config(first, multiple, last, false)));
        String activity = text(draft, "id");
        var revision = create(author, ACTIVITIES + "/" + activity + "/revisions", Map.of("expectedVersion", version(draft)));
        String placement = newKey();
        int version = saveQuizDocument(author, path, lesson.id(), placement, text(revision, "id"), lesson.version());
        String release = publish(author, path, version);
        return new PublishedQuiz(author, id, lesson.id(), placement, release, activity, version, first, multiple, last);
    }

    private int saveQuizDocument(Session author, String course, String lesson, String placement, String revision,
                                 int courseVersion) throws Exception {
        var draft = document(lesson, newKey(), "Сначала изучите пример, затем ответьте на вопросы");
        ((ArrayNode) draft.path("blocks")).addObject().put("id", placement).put("type", "quiz")
                .put("section", "lecture").put("required", true).put("activityRevisionId", revision);
        var saved = put(author, course + "/lessons/" + lesson + "/document",
                Map.of("expectedVersion", courseVersion, "document", draft));
        return version(saved);
    }

    private String publish(Session author, String coursePath, int version) throws Exception {
        var verified = preflight(author, coursePath, version);
        assertThat(text(verified, "status")).as("Проверка снимка: %s", verified).isEqualTo("passed");
        return text(create(author, coursePath + "/releases",
                Map.of("expectedDraftVersion", version, "preflightId", text(verified, "id"))), "id");
    }

    private static void assertSafeQuiz(JsonNode lesson) {
        var quiz = lesson.at("/document/blocks/1/quiz");
        assertThat(quiz.path("questions").size()).isEqualTo(3);
        assertThat(quiz.at("/questions/0/options/0/text").asText()).isNotBlank();
        assertThat(lesson.toString()).doesNotContain("correctOptionIds", "explanation", EXPLANATION);
    }

    private JsonNode submit(Session student, String block, Object payload, String key) throws Exception {
        return body(expect(request("POST", block + "/checks", student, payload, key, true), 202));
    }

    private String firstPassedAt(String runId, String placement) {
        return db.sql("SELECT first_passed_at::text FROM learning_placement_progress WHERE run_id=? AND placement_id=?")
                .params(UUID.fromString(runId), UUID.fromString(placement)).query(String.class).single();
    }

    private static String blockPath(String runId, String placement) {
        return RUNS + runId + "/blocks/" + placement;
    }

    private static String newKey() {
        return UUID.randomUUID().toString();
    }

    private static Map<String, Object> config(Question first, Question multiple, Question last, boolean changed) {
        return Map.of("title", "Проверка примера", "instructions", "Ответьте на все три вопроса", "passingPercent", 67,
                "questions", List.of(first.config("single", List.of(changed ? first.other() : first.correct())),
                        multiple.config("multiple", List.of(multiple.correct(), multiple.other())),
                        last.config("single", List.of(last.correct()))));
    }

    private record Question(String id, String correct, String other) {
        static Question create() {
            return new Question(newKey(), newKey(), newKey());
        }

        Map<String, Object> config(String type, List<String> correctIds) {
            return Map.of("id", id, "type", type, "prompt", "Какие условия выполнены?",
                    "options", List.of(Map.of("id", correct, "text", "Первый вариант"),
                            Map.of("id", other, "text", "Второй вариант")),
                    "correctOptionIds", correctIds, "explanation", EXPLANATION);
        }

        Map<String, Object> answer(List<String> optionIds) {
            return Map.of("questionId", id, "optionIds", optionIds);
        }
    }

    private record PublishedQuiz(Session author, String course, String lesson, String placement, String release,
                                 String activity, int draftVersion, Question question, Question multiple, Question last) {
        Map<String, Object> config(boolean changed) {
            return InteractiveQuizIntegrationTest.config(question, multiple, last, changed);
        }

        Map<String, Object> answers(boolean newRevision, boolean completeMultiple) {
            var options = completeMultiple ? List.of(multiple.other(), multiple.correct()) : List.of(multiple.correct());
            return Map.of("answers", List.of(question.answer(List.of(newRevision ? question.other() : question.correct())),
                    multiple.answer(options), last.answer(List.of(last.correct()))));
        }
    }
}
