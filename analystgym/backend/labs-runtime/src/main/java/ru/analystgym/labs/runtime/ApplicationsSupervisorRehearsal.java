package ru.analystgym.labs.runtime;

import static ru.analystgym.labs.runtime.TargetRequests.JSON_MAPPER;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Исполняет конечный список вызовов в одной свежей среде до снятия снимка. */
final class ApplicationsSupervisorRehearsal {
    private static final int MAX_ACTIONS = 10;
    private static final int MAX_JOURNAL_BYTES = 1_048_576;

    private record Action(String stepId, ObjectNode request) { }

    @FunctionalInterface
    interface Permit {
        void require() throws IOException;
    }

    private ApplicationsSupervisorRehearsal() { }

    static JsonNode run(ApplicationsSupervisorTarget workspace, ApplicationsSupervisorHttp http, JsonNode payload,
                        ApplicationsSupervisor.Settings settings, Instant deadline, Permit permit)
            throws IOException, InterruptedException {
        List<Action> actions = actions(payload);
        var result = JSON_MAPPER.createObjectNode().put("kind", "rest_rehearsal");
        var journal = result.putArray("journal");
        int accumulated = 0;
        for (var action : actions) {
            permit.require();
            UUID id = UUID.randomUUID();
            Instant targetDeadline = Instant.now().plusMillis(settings.targetDeadlineMs());
            var response = workspace.execute(http, id, action.request(),
                    targetDeadline.isBefore(deadline) ? targetDeadline : deadline, settings.requestBytes(),
                    settings.responseBytes(), settings.fileBytes());
            var entry = JSON_MAPPER.createObjectNode().put("operationId", id.toString()).put("stepId", action.stepId());
            entry.set("request", journalRequest(action.request()));
            entry.set("response", journalResponse(response));
            accumulated += JSON_MAPPER.writeValueAsBytes(entry).length + 1;
            if (accumulated > MAX_JOURNAL_BYTES) throw new IOException("Журнал эталона превышает лимит");
            journal.add(entry);
        }
        permit.require();
        result.set("state", workspace.inspect(http, "/_control/snapshot", deadline, settings.responseBytes()));
        if (JSON_MAPPER.writeValueAsBytes(result).length > MAX_JOURNAL_BYTES) {
            throw new IOException("Снимок и журнал эталона превышают общий лимит");
        }
        return result;
    }

    private static List<Action> actions(JsonNode payload) {
        var actions = payload.path("actions");
        if (!payload.isObject() || payload.size() != 1 || !actions.isArray()
                || actions.isEmpty() || actions.size() > MAX_ACTIONS) {
            throw new IllegalArgumentException("Эталон требует от 1 до 10 действий");
        }
        var result = new ArrayList<Action>();
        for (var node : actions) {
            var request = node.path("request");
            String stepId = node.path("stepId").asText("");
            if (!node.isObject() || node.size() != 2 || !node.path("stepId").isTextual()
                    || !stepId.matches("[A-Za-z0-9_-]{1,64}") || !(request instanceof ObjectNode input)) {
                throw new IllegalArgumentException("Неизвестное действие эталона");
            }
            result.add(new Action(stepId, input));
        }
        return result;
    }

    private static ObjectNode journalRequest(ObjectNode request) {
        var copy = request.deepCopy();
        if (copy.path("body") instanceof ObjectNode body) {
            body.remove("bytesBase64");
            if (body.path("file") instanceof ObjectNode file) file.remove("bytesBase64");
        }
        return copy;
    }

    private static ObjectNode journalResponse(ObjectNode response) {
        if (response.path("download") instanceof ObjectNode download) download.remove("bytesBase64");
        return response;
    }
}
