/* Регрессии построения учебного REST-запроса и границы учебной авторизации. */
const test = require('node:test');
const assert = require('node:assert/strict');
const { readFileSync } = require('node:fs');
const { join } = require('node:path');
const vm = require('node:vm');

function rest() {
  const env = { window: {}, URLSearchParams, CourseLessons: { esc: value => String(value), path: encodeURIComponent } };
  vm.runInNewContext(readFileSync(join(__dirname, '../assets/js/course-rest.js'), 'utf8'), env);
  return env.window.CourseRest;
}

test('Учебная команда раскрывает параметр пути и сохраняет точное исходное тело и учебный ключ', () => {
  const api = rest();
  const request = { ...api.defaultRequest(), method: 'PATCH', pathTemplate: '/applications/{id}',
    pathParameters: [{ name: 'id', value: '42', enabled: true }], query: [{ name: 'trace', value: '', enabled: false }],
    headers: [{ name: 'Idempotency-Key', value: 'lesson-42', enabled: true }],
    body: { mode: 'raw', mediaType: 'application/merge-patch+json', text: '{\n  "status": "APPROVED"\n}' } };
  const command = api.operationCommand(request, 'bearer', 'session-write');
  assert.equal(command.path, '/applications/42');
  assert.equal(command.body.text, request.body.text);
  assert.equal(command.query[0].enabled, false);
  assert.equal(command.headers[0].value, 'lesson-42');
  assert.equal(command.auth.credentialRef, 'session-write');
  assert.equal(command.auth.mode, 'bearer');
  assert.equal(command.kind, 'rest');
});

test('Конструктор принимает относительный путь, а заголовок авторизации остаётся отдельным', () => {
  const api = rest();
  for (const pathTemplate of ['https://example.test/applications', '//example.test/applications', '/applications?q=two', '/applications/{id}']) {
    assert.throws(() => api.operationCommand({ ...api.defaultRequest(), pathTemplate }, 'none'), error => Boolean(error.editorMessage));
  }
  const headers = [{ name: 'authorization', value: 'учебное значение', enabled: true }];
  assert.throws(() => api.operationCommand({ ...api.defaultRequest(), headers }, 'bearer'), error => Boolean(error.editorMessage));
  const command = api.operationCommand({ ...api.defaultRequest(), headers: [{ ...headers[0], enabled: false }] }, 'none', 'unused');
  assert.equal(command.headers.length, 0);
  assert.equal(Object.hasOwn(command.auth, 'credentialRef'), false);
});

test('Файловое тело из формы содержит ссылку и название для multipart', () => {
  const api = rest();
  const fields = { method: 'POST', pathTemplate: '/applications/7/attachments', bodyMode: 'multipart',
    assetId: '  30000000-0000-4000-8000-000000000001  ', fileTitle: ' Вложение ' };
  const host = { querySelector: selector => {
    const name = /^\[data-rest-field="([A-Za-z]+)"\]$/.exec(selector)?.[1];
    return name ? { value: fields[name] } : null;
  } };
  assert.deepEqual({ ...api.readFields(host).body }, { mode: 'multipart',
    assetId: '30000000-0000-4000-8000-000000000001', title: ' Вложение ' });
  fields.bodyMode = 'binary';
  assert.deepEqual({ ...api.readFields(host).body }, { mode: 'binary', assetId: '30000000-0000-4000-8000-000000000001' });
});

test('Ученик видит нужные секции, а редактор сохраняет все настройки запроса', () => {
  const api = rest();
  const request = api.defaultRequest();
  const locked = api.requestFields(request, []);
  assert.doesNotMatch(locked, /data-rest-pairs="(?:query|headers)"/);
  assert.match(api.requestFields(request, ['query']), /data-rest-pairs="query"/);
  assert.match(api.requestFields(request, [], true), /data-rest-pairs="headers"/);
  const form = api.requestFields({ ...request, method: 'POST', pathTemplate: '/token',
    body: {mode: 'raw', mediaType: 'application/x-www-form-urlencoded', text: 'grant_type=client_credentials&scope=read'} }, ['body']);
  assert.doesNotMatch(form, /data-rest-form-name|Способ получения токена \(grant_type\)/);
  assert.match(form, /<textarea[^>]*data-rest-field="rawText"[^>]*>grant_type=client_credentials&scope=read<\/textarea>/);
  assert.match(form, /aria-describedby=/);
});

// Новичка сбивает пустой раздел с кнопкой «Добавить строку»: автор может запретить добавление настройкой fixedRows.
test('fixedRows убирает добавление строк, скрывает пустые разделы и оставляет значения доступными', () => {
  const api = rest();
  const fields = ['query', 'headers'];
  const empty = api.defaultRequest();
  assert.match(api.requestFields(empty, fields, false, true), /data-pair-add/);
  assert.doesNotMatch(api.requestFields(empty, fields, false, true, fields), /data-pair-add|data-rest-pairs/);
  const filled = { ...empty, query: [{ name: 'status', value: 'NEW', enabled: true }],
    headers: [{ name: 'Accept', value: 'application/json', enabled: true }] };
  const html = api.requestFields(filled, fields, false, true, fields);
  assert.doesNotMatch(html, /data-pair-(?:add|remove)/);
  assert.match(html, /data-pair-value value="NEW"/);
  assert.match(html, /data-pair-value value="application\/json"/);
  assert.doesNotMatch(html, /data-pair-value[^>]*disabled/);
});

// Автор оставляет только нужные форматы bodyModes, чтобы новичок не выбирал между незнакомыми словами.
test('bodyModes сокращает список форматов, один формат показан без списка, «Без тела» скрывает раздел', () => {
  const api = rest();
  const empty = api.defaultRequest();
  const json = { ...empty, method: 'POST', body: { mode: 'raw', mediaType: 'application/json', text: '{}' } };
  const show = (request, modes) => api.requestFields(request, ['body'], false, true, [], modes);
  const all = show(json);
  for (const mode of ['none', 'raw', 'binary', 'multipart']) assert.match(all, new RegExp(`<option value="${mode}"`));
  assert.match(all, /<option value="raw" selected>Текст \(JSON\)</);
  assert.doesNotMatch(show(json, ['none', 'raw']), /<option value="(?:binary|multipart)"/);
  const single = show(json, ['raw']);
  assert.match(single, /type="hidden" data-rest-field="bodyMode" value="raw"/);
  assert.doesNotMatch(single, /Формат тела|<textarea[^>]*disabled/);
  assert.match(show(empty, ['none']), /<fieldset class="rest-request-section" hidden><legend>Тело запроса/);
  assert.match(show(empty, ['none', 'raw']), /<fieldset class="rest-request-section" ><legend>Тело запроса/);
  assert.match(api.requestFields(json, [], true, false, [], ['raw']), /<option value="multipart"/);
});

test('Закреплённый формат показан без стрелки, разрешённый формат и raw-тело доступны для редактирования', () => {
  const api = rest();
  const request = { ...api.defaultRequest(), method: 'POST', pathTemplate: '/token',
    body: { mode: 'raw', mediaType: 'application/json', text: '{}' } };
  const locked = api.requestFields(request, [], false, true);
  assert.match(locked, /type="hidden" data-rest-field="bodyMode" value="raw"/);
  assert.doesNotMatch(locked, /<select[^>]*data-rest-field="bodyMode"/);
  const editable = api.requestFields(request, ['method', 'path', 'query', 'headers', 'body'], false, true);
  assert.match(editable, /<select[^>]*data-rest-field="bodyMode">/);
  assert.doesNotMatch(editable, /(?:select|textarea|input)[^>]*data-rest-field="(?:method|pathTemplate|bodyMode|mediaType|rawText)"[^>]*disabled/);
});

test('Raw JSON и обычные заголовки видны, служебные заголовки платформы скрыты', () => {
  const api = rest();
  const request = { ...api.defaultRequest(), method: 'POST', pathTemplate: '/token',
    headers: [{ name: 'Accept', value: 'application/json', enabled: true },
      { name: 'X-Lab-Signature', value: 'platform-secret', enabled: true }],
    body: { mode: 'raw', mediaType: 'application/json', text: '{\n  "client_id": "demo-client"\n}' } };
  const html = api.requestFields(request, ['body'], false, true);
  assert.match(html, /rest-request-address[\s\S]*POST \/token[\s\S]*rest-send/);
  assert.match(html, /value="Accept"/);
  assert.doesNotMatch(html, /platform-secret|X-Lab-Signature/);
  assert.match(html, /<textarea[^>]*>\{\n  "client_id": "demo-client"\n\}<\/textarea>/);
  assert.equal(api.operationCommand({ ...request, headers: request.headers.slice(0, 1) }, 'none').body.text, request.body.text);
});

// Список из десяти технических строк не объяснял ошибку: на виду остаётся одна причина, повторы фраз объединяются.
test('При неверном ответе на виду первое невыполненное условие, остальные свёрнуты без повторов', () => {
  const api = rest();
  const html = api.mistake([{ message: 'Код 200', state: 'passed' }, { message: 'Только одобренные', state: 'passed' },
    { message: 'Только одобренные', state: 'failed' }, { message: 'Сначала новые', state: 'failed' }]);
  assert.match(html, /<strong>Только одобренные<\/strong>/);
  assert.match(html, /выполнено 1 из 3/);
  assert.equal(html.match(/<li/g).length, 3);
  assert.ok(html.indexOf('Сначала новые') > html.indexOf('<details>'));
  assert.doesNotMatch(api.mistake([{ message: 'Код 200', state: 'failed' }]), /<details>/);
  assert.match(api.mistake([]), /не соответствует заданию/);
});

test('Быстрый результат виден сразу, а долгое ожидание и сбои не нагружают сервер', () => {
  const api = rest();
  const delays = [];
  for (let attempt = 0; api.pollDelay(attempt, 0) !== undefined; attempt++) delays.push(api.pollDelay(attempt, 0));
  assert.ok(delays[0] <= 200, 'первый вопрос не ждёт две секунды');
  assert.ok(delays.every((delay, index) => index === 0 || delay >= delays[index - 1]), 'паузы только растут');
  assert.equal(delays.at(-1), 2000);
  const total = delays.reduce((sum, delay) => sum + delay, 0);
  assert.ok(total >= 30000 && total < 35000, 'общее ожидание прежнее, около 30 секунд');
  assert.equal(api.pollDelay(0, 1), 4000);
  assert.equal(api.pollDelay(3, 2), 8000);
});

test('Получение токена не предъявляет Bearer от предыдущего запроса', () => {
  const api = rest();
  const command = api.operationCommand({ ...api.defaultRequest(), method: 'POST', pathTemplate: '/token' }, 'bearer', 'previous-token');
  assert.equal(command.auth.mode, 'none');
  assert.equal(Object.hasOwn(command.auth, 'credentialRef'), false);
});

// Публикация курса опирается на этот итог, поэтому обрыв чтения и незачёт не должны выглядеть успехом.
test('Прогон решения автора ждёт итог, переживает обрыв связи и называет невыполненное условие', async () => {
  const run = async answers => {
    const env = { window: {}, setTimeout: next => next(), crypto: { randomUUID: () => 'key' }, CourseLessons: { path: encodeURIComponent },
      Api: { post: async () => ({ operationId: 'op' }), get: async () => { const next = answers.shift(); if (next instanceof Error) throw next; return next; } } };
    vm.runInNewContext(readFileSync(join(__dirname, '../assets/js/course-rest.js'), 'utf8'), env);
    return { ...await env.window.CourseRest.rehearse('preview', 'block', () => true) };
  };
  assert.deepEqual(await run([{ status: 'running' }, new Error('обрыв'), { status: 'succeeded', result: { outcome: 'passed', feedback: [] } }]),
    { outcome: 'passed', message: '' });
  assert.deepEqual(await run([{ status: 'succeeded', result: { outcome: 'incorrect', feedback: [{ state: 'passed', message: 'А' }, { state: 'failed', message: 'Б' }] } }]),
    { outcome: 'incorrect', message: 'Б' });
  assert.equal((await run([{ status: 'failed' }])).outcome, 'technical_error');
});
