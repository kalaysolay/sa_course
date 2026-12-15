import { createStore, failure } from './provider.mjs';

export function createLab() {
  const store = createStore();
  return {
    createGiftDeclaration({ correlationId }) {
      return failure('NOT_IMPLEMENTED', correlationId);
    },
    getGiftDeclaration: store.read,
    snapshot: store.snapshot
  };
}
