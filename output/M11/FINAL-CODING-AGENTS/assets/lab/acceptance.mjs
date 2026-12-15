import assert from 'node:assert/strict';
import path from 'node:path';
import test from 'node:test';
import { pathToFileURL } from 'node:url';

const file = path.resolve(process.argv[2] ?? './service.mjs');
const { createLab } = await import(pathToFileURL(file));
const owner = 'EMP-ANON-001';
const other = 'EMP-ANON-002';

function request(correlationId, fields = {}, actor = owner) {
  return {
    actor,
    correlationId,
    declaration: {
      intentId: 'INTENT-EXAMPLE-001',
      employeeRef: owner,
      giftCategory: 'OTHER',
      giftDate: '2026-08-20',
      amount: { value: '125.00', currency: 'KZT' },
      ...fields
    }
  };
}

function expectCreated(response, correlationId) {
  assert.equal(response.ok, true);
  assert.equal(response.status, 'SUBMITTED');
  assert.equal(response.correlationId, correlationId);
  assert.equal(typeof response.declarationId, 'string');
  assert.ok(response.declarationId.length > 0);
  assert.equal(new Date(response.createdAt).toISOString(), response.createdAt);
}

function expectError(response, code, correlationId) {
  assert.deepEqual(response, { ok: false, code, correlationId });
}

test('A01. Владелец создаёт и читает декларацию', () => {
  const lab = createLab();
  const created = lab.createGiftDeclaration(request('C01'));
  expectCreated(created, 'C01');
  const found = lab.getGiftDeclaration({
    actor: owner, declarationId: created.declarationId, correlationId: 'R01'
  });
  assert.deepEqual(found, { ...created, correlationId: 'R01' });
  assert.deepEqual(Object.keys(found).sort(), [
    'correlationId', 'createdAt', 'declarationId', 'ok', 'status'
  ]);
  assert.deepEqual(lab.snapshot(), { count: 1 });
});

test('A02. Технический повтор возвращает исходный результат', () => {
  const lab = createLab();
  const firstRequest = request('C02');
  const first = lab.createGiftDeclaration(firstRequest);
  expectCreated(first, 'C02');
  const declaration = Object.fromEntries(Object.entries(firstRequest.declaration).reverse());
  declaration.description = '';
  const repeated = lab.createGiftDeclaration({ actor: owner, declaration, correlationId: 'C03' });
  assert.deepEqual(repeated, { ...first, correlationId: 'C03' });
  assert.deepEqual(lab.snapshot(), { count: 1 });
});

test('A03. Потеря ответа и повтор заканчиваются чтением одной декларации', () => {
  const lab = createLab();
  const sent = request('C04');
  // Ответ провайдера не доходит до Portal. Стенд помнит его для независимой сверки.
  const providerResult = lab.createGiftDeclaration(sent);
  const portalResult = { ok: false, code: 'UNKNOWN_OUTCOME', correlationId: sent.correlationId };
  expectError(portalResult, 'UNKNOWN_OUTCOME', 'C04');
  expectCreated(providerResult, 'C04');
  const recovered = lab.createGiftDeclaration({ ...sent, correlationId: 'C05' });
  expectCreated(recovered, 'C05');
  assert.deepEqual(lab.getGiftDeclaration({
    actor: owner, declarationId: recovered.declarationId, correlationId: 'R03'
  }), { ...providerResult, correlationId: 'R03' });
  assert.deepEqual(lab.snapshot(), { count: 1 });
});

test('A04. Изменение суммы при том же намерении даёт конфликт без записи', () => {
  const lab = createLab();
  const first = lab.createGiftDeclaration(request('C06'));
  expectCreated(first, 'C06');
  const changed = lab.createGiftDeclaration(request('C07', {
    amount: { value: '126.00', currency: 'KZT' }
  }));
  expectError(changed, 'INTENT_CONFLICT', 'C07');
  assert.deepEqual(lab.createGiftDeclaration(request('C08')), { ...first, correlationId: 'C08' });
  assert.deepEqual(lab.snapshot(), { count: 1 });
});

test('A05. Чужая и отсутствующая декларации дают одинаковый отказ', () => {
  const lab = createLab();
  const created = lab.createGiftDeclaration(request('C09'));
  expectCreated(created, 'C09');
  const denied = lab.getGiftDeclaration({
    actor: other, declarationId: created.declarationId, correlationId: 'R05'
  });
  const missing = lab.getGiftDeclaration({
    actor: other, declarationId: 'DECL-404', correlationId: 'R06'
  });
  expectError(denied, 'NOT_FOUND', 'R05');
  assert.deepEqual(missing, { ...denied, correlationId: 'R06' });
  expectError(lab.getGiftDeclaration({
    actor: '', declarationId: created.declarationId, correlationId: 'R-NO-ACTOR'
  }), 'FORBIDDEN', 'R-NO-ACTOR');
  assert.deepEqual(lab.getGiftDeclaration({
    actor: owner, declarationId: created.declarationId, correlationId: 'R07'
  }), { ...created, correlationId: 'R07' });
  assert.deepEqual(lab.snapshot(), { count: 1 });
});

test('A06. Некорректный ввод отклоняется без резервирования намерения', () => {
  const lab = createLab();
  const invalidFields = [
    { intentId: '' }, { giftDate: '2026-02-30' }, { employeeRef: '' }, { giftCategory: 'NEWS' },
    { amount: { value: '125.0', currency: 'KZT' } }, { amount: { value: 125, currency: 'KZT' } },
    { amount: { value: '125.00', currency: 'USD' } }, { description: null }
  ];
  invalidFields.forEach((fields, index) => {
    const correlationId = `BAD-${index + 1}`;
    expectError(lab.createGiftDeclaration(request(correlationId, fields)), 'VALIDATION_FAILED', correlationId);
  });
  assert.deepEqual(lab.snapshot(), { count: 0 });
  expectCreated(lab.createGiftDeclaration(request('C10')), 'C10');
  assert.deepEqual(lab.snapshot(), { count: 1 });
});

test('A07. Создание от чужого имени запрещено, намерения субъектов независимы', () => {
  const lab = createLab();
  expectError(lab.createGiftDeclaration(request('C11', { employeeRef: other })), 'FORBIDDEN', 'C11');
  expectError(lab.createGiftDeclaration(request('C12', {}, '')), 'FORBIDDEN', 'C12');
  assert.deepEqual(lab.snapshot(), { count: 0 });
  const first = lab.createGiftDeclaration(request('C13'));
  const second = lab.createGiftDeclaration(request('C14', { employeeRef: other }, other));
  expectCreated(first, 'C13');
  expectCreated(second, 'C14');
  assert.notEqual(second.declarationId, first.declarationId);
  assert.deepEqual(lab.snapshot(), { count: 2 });
});

test('A08. Новый intentId с теми же данными создаёт вторую декларацию', () => {
  const lab = createLab();
  const first = lab.createGiftDeclaration(request('C15'));
  const second = lab.createGiftDeclaration(request('C16', { intentId: 'INTENT-EXAMPLE-002' }));
  expectCreated(first, 'C15');
  expectCreated(second, 'C16');
  assert.notEqual(second.declarationId, first.declarationId);
  assert.deepEqual(lab.snapshot(), { count: 2 });
});
