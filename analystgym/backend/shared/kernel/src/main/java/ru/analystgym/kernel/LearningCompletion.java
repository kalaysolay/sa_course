package ru.analystgym.kernel;

import java.time.Instant;
import java.util.UUID;

/** Терминальный результат проверки, доставляемый в проекцию учебного прогресса. */
public record LearningCompletion(long sequence, UUID checkId, UUID runId, UUID placementId,
                                 String outcome, Instant occurredAt) {
}
