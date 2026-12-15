import { checkCreation, createStore, failure, result } from '../provider.mjs';

export function createLab() {
  const store = createStore();
  const byIntent = new Map();
  return {
    createGiftDeclaration(command) {
      const { actor, declaration, correlationId } = command;
      const checked = checkCreation(command);
      if (!checked.ok) return checked;

      const key = JSON.stringify([actor, declaration.intentId]);
      const previous = byIntent.get(key);
      if (previous) {
        if (previous.content !== checked.content) {
          return failure('INTENT_CONFLICT', correlationId);
        }
        return result(previous, correlationId);
      }

      const record = store.create(actor, checked.content);
      byIntent.set(key, record);
      return result(record, correlationId);
    },
    getGiftDeclaration: store.read,
    snapshot: store.snapshot
  };
}
