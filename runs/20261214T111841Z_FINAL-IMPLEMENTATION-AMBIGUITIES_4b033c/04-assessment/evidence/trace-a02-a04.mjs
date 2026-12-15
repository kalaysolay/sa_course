import { createHash } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { pathToFileURL } from 'node:url';

const candidate = process.argv[2];
const candidatePath = resolve(candidate);
const { createLab } = await import(pathToFileURL(candidatePath));
const actor = 'EMP-ANON-001';
const intentId = 'INTENT-EXAMPLE-001';

function request(correlationId, amount = '125.00') {
  return {
    actor,
    correlationId,
    declaration: {
      intentId,
      employeeRef: actor,
      giftCategory: 'OTHER',
      giftDate: '2026-08-20',
      amount: { value: amount, currency: 'KZT' }
    }
  };
}

function observe(lab, input) {
  const response = lab.createGiftDeclaration(input);
  return { input, response, count: lab.snapshot().count };
}

const a02 = createLab();
const a02InitialCount = a02.snapshot().count;
const initial = request('C02');
const first = observe(a02, initial);
const declaration = Object.fromEntries(Object.entries(initial.declaration).reverse());
declaration.description = '';
const repeated = observe(a02, { actor, declaration, correlationId: 'C03' });

const a03 = createLab();
const a03InitialCount = a03.snapshot().count;
const sent = request('C04');
const hidden = observe(a03, sent);
const portal = { ok: false, code: 'UNKNOWN_OUTCOME', correlationId: 'C04' };
const recovered = observe(a03, { ...sent, correlationId: 'C05' });
const readInput = { actor, declarationId: recovered.response.declarationId, correlationId: 'R03' };
const read = { input: readInput, response: a03.getGiftDeclaration(readInput), count: a03.snapshot().count };

const a04 = createLab();
const a04InitialCount = a04.snapshot().count;
const created = observe(a04, request('C06'));
const changed = observe(a04, request('C07', '126.00'));
const original = observe(a04, request('C08'));

console.log(JSON.stringify({
  node: process.version,
  candidate,
  sha256: createHash('sha256').update(readFileSync(candidatePath)).digest('hex'),
  A02: { initialCount: a02InitialCount, first, repeated },
  A03: { initialCount: a03InitialCount, hidden, portal, recovered, read },
  A04: { initialCount: a04InitialCount, created, changed, original }
}, null, 2));
