import assert from 'node:assert/strict';
import path from 'node:path';
import { pathToFileURL } from 'node:url';

const candidate = path.resolve(process.argv[2] ?? './service.mjs');
const { createLab } = await import(pathToFileURL(candidate));
const lab = createLab();
const sent = {
  actor: 'EMP-ANON-001',
  correlationId: 'C04',
  declaration: {
    intentId: 'INTENT-EXAMPLE-001',
    employeeRef: 'EMP-ANON-001',
    giftCategory: 'OTHER',
    giftDate: '2026-08-20',
    amount: { value: '125.00', currency: 'KZT' }
  }
};

const countBefore = lab.snapshot().count;
const first = lab.createGiftDeclaration(sent);
const countAfterFirst = lab.snapshot().count;
const portal = { ok: false, code: 'UNKNOWN_OUTCOME', correlationId: sent.correlationId };
const retry = { ...sent, correlationId: 'C05' };
const recovered = lab.createGiftDeclaration(retry);
const countAfterRetry = lab.snapshot().count;
const read = lab.getGiftDeclaration({
  actor: retry.actor,
  declarationId: recovered.declarationId,
  correlationId: 'R03'
});
const countAfterRead = lab.snapshot().count;

assert.deepEqual(portal, { ok: false, code: 'UNKNOWN_OUTCOME', correlationId: 'C04' });
assert.equal(first.ok, true);
assert.equal(first.status, 'SUBMITTED');
assert.equal(first.correlationId, 'C04');
assert.ok(first.declarationId);
assert.equal(new Date(first.createdAt).toISOString(), first.createdAt);
assert.equal(retry.declaration.intentId, sent.declaration.intentId);
assert.notEqual(retry.correlationId, sent.correlationId);
assert.deepEqual(recovered, { ...first, correlationId: 'C05' });
assert.deepEqual(read, { ...first, correlationId: 'R03' });
assert.deepEqual([countBefore, countAfterFirst, countAfterRetry, countAfterRead], [0, 1, 1, 1]);

console.log(JSON.stringify({
  firstIntentId: sent.declaration.intentId,
  retryIntentId: retry.declaration.intentId,
  first, portal, recovered, read,
  counts: { countBefore, countAfterFirst, countAfterRetry, countAfterRead }
}, null, 2));
