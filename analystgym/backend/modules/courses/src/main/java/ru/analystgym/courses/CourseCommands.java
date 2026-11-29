package ru.analystgym.courses;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.analystgym.content.LessonProblem;

/** Привязывает ключ команды и её ответ к той же транзакции, что и изменение курса. */
@Service
public class CourseCommands {
    private final JdbcClient db;
    private final ObjectMapper json;

    public CourseCommands(JdbcClient db, ObjectMapper json) {
        this.db = db;
        this.json = json;
    }

    /** Повтор возвращает сохранённый результат. Проверка актуальных прав выполняется до вызова. */
    @Transactional
    public JsonNode once(UUID owner, String scope, UUID key, JsonNode body, Supplier<?> action) {
        String hash = hash(body);
        int inserted = db.sql("""
                INSERT INTO lesson_command_receipts(owner_id,scope,command_key,body_hash)
                VALUES (?, ?, ?, ?) ON CONFLICT DO NOTHING
                """).params(owner, scope, key, hash).update();
        if (inserted == 0) {
            return db.sql("""
                    SELECT body_hash, response::text FROM lesson_command_receipts
                    WHERE owner_id=? AND scope=? AND command_key=?
                    """).params(owner, scope, key).query((row, index) -> {
                        if (!hash.equals(row.getString(1))) {
                            throw LessonProblem.conflict("idempotency_conflict", "Этот ключ уже использован с другими данными");
                        }
                        return read(row.getString(2), JsonNode.class);
                    }).single();
        }
        JsonNode response = json.valueToTree(action.get());
        db.sql("""
                UPDATE lesson_command_receipts SET response=CAST(? AS jsonb)
                WHERE owner_id=? AND scope=? AND command_key=?
                """).params(write(response), owner, scope, key).update();
        return response;
    }

    /** JSON для Postgres и снимков. */
    public String write(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Невозможно записать снимок курса", e);
        }
    }

    /** Чтение внутреннего сохранённого формата. */
    public <T> T read(String value, Class<T> type) {
        try {
            return json.readValue(value, type);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Невозможно прочитать снимок курса", e);
        }
    }

    /** Хеш канонического JSON, независимый от порядка ключей объекта. */
    public String hash(Object value) {
        try {
            var canon = canonical(json.valueToTree(value));
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(write(canon).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private JsonNode canonical(JsonNode node) {
        if (node.isObject()) {
            var fields = new TreeMap<String, JsonNode>();
            node.fields().forEachRemaining(field -> fields.put(field.getKey(), canonical(field.getValue())));
            return json.createObjectNode().setAll(fields);
        }
        if (node.isArray()) {
            var array = json.createArrayNode();
            node.forEach(child -> array.add(canonical(child)));
            return array;
        }
        return node;
    }
}
