/* Регрессии построения учебного REST-запроса и границы учебной авторизации. */
const test = require('node:test');
const assert = require('node:assert/strict');
const { readFileSync } = require('node:fs');
const { join } = require('node:path');
const vm = require('node:vm');

function rest() {
  const env = { window: {}, CourseLessons: { esc: value => String(value), path: encodeURIComponent } };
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
