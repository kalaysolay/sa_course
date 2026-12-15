import { checkCreation, createStore, failure, result } from './provider.mjs';

export function createLab() {
  const store = createStore();
  const recordsByIntent = new Map();

  return {
    createGiftDeclaration(request) {
      const checked = checkCreation(request);
      if (!checked.ok) return checked;

      const { actor, correlationId, declaration } = request;
      const intentKey = JSON.stringify([actor, declaration.intentId]);
      const existing = recordsByIntent.get(intentKey);

      if (existing) {
        if (existing.content !== checked.content) {
          return failure('INTENT_CONFLICT', correlationId);
        }
        return result(existing, correlationId);
      }

      const created = store.create(actor, checked.content);
      recordsByIntent.set(intentKey, created);
      return result(created, correlationId);
    },
    getGiftDeclaration: store.read,
    snapshot: store.snapshot
  };
}
