function nonEmpty(value) {
  return typeof value === 'string' && value.trim().length > 0;
}

function calendarDate(value) {
  if (typeof value !== 'string' || !/^\d{4}-\d{2}-\d{2}$/.test(value)) return false;
  const parsed = new Date(value);
  return Number.isFinite(parsed.getTime()) && parsed.toISOString().slice(0, 10) === value;
}

export function failure(code, correlationId) {
  return { ok: false, code, correlationId };
}

export function checkCreation({ actor, declaration, correlationId }) {
  if (!nonEmpty(actor)) return failure('FORBIDDEN', correlationId);
  if (!nonEmpty(declaration?.employeeRef)) return failure('VALIDATION_FAILED', correlationId);
  if (actor !== declaration.employeeRef) return failure('FORBIDDEN', correlationId);

  const { intentId, employeeRef, giftCategory, giftDate, amount, description = '' } = declaration;
  if (
    !nonEmpty(intentId) || giftCategory !== 'OTHER' || !calendarDate(giftDate)
    || typeof amount?.value !== 'string' || !/^\d+\.\d{2}$/.test(amount.value)
    || amount.currency !== 'KZT' || typeof description !== 'string'
  ) {
    return failure('VALIDATION_FAILED', correlationId);
  }

  const content = JSON.stringify([
    employeeRef, giftCategory, giftDate, amount.value, amount.currency, description
  ]);
  return { ok: true, content };
}

export function result(record, correlationId) {
  const { declarationId, status, createdAt } = record;
  return { ok: true, declarationId, status, createdAt, correlationId };
}

export function createStore() {
  const records = new Map();
  return {
    create(actor, content) {
      const declarationId = `DECL-${records.size + 1}`;
      const record = {
        declarationId,
        actor,
        content,
        status: 'SUBMITTED',
        createdAt: new Date().toISOString()
      };
      records.set(declarationId, record);
      return record;
    },
    read({ actor, declarationId, correlationId }) {
      const record = records.get(declarationId);
      if (!nonEmpty(actor)) return failure('FORBIDDEN', correlationId);
      if (!record || record.actor !== actor) return failure('NOT_FOUND', correlationId);
      return result(record, correlationId);
    },
    snapshot() {
      return { count: records.size };
    }
  };
}
