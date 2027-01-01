/* Путь «написал решение → зарегистрировался → получил разбор»; запуск: node --test tests/first-review.test.cjs. */
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

const read = file => fs.readFileSync(path.join(__dirname, '..', file), 'utf8');
const response = (data, status = 200) => new Response(JSON.stringify(data), { status, headers: { 'Content-Type': 'application/json' } });
const storage = map => ({ getItem: k => map.get(k) ?? null, setItem: (k, v) => map.set(k, v), removeItem: k => map.delete(k) });

/** Браузер гостя с сервером, который принимает вход и регистрацию; диалоги записываются в asked. */
async function guest({ local = new Map(), session = new Map(), answer = false } = {}) {
  const events = new EventTarget(), document = new EventTarget();
  Object.assign(document, { cookie: '', readyState: 'complete' });
  const asked = [], sent = [];
  let user = null;
  const c = {
    document, navigator: {}, crypto: require('node:crypto').webcrypto, Event, TextEncoder, AbortSignal, console, setTimeout, clearTimeout, URLSearchParams,
    location: { protocol: 'http:', pathname: '/task.html', search: '', reload() {} },
    addEventListener: events.addEventListener.bind(events), dispatchEvent: events.dispatchEvent.bind(events),
    localStorage: storage(local), sessionStorage: storage(session), SA_DATA: { tasks: [] },
    AppUI: { confirm: async options => { asked.push(options); return answer; } },
    fetch: async (url, options = {}) => {
      if (['/api/tasks', '/api/collections'].includes(url)) return response([]);
      if (['/api/health', '/api/dictionaries', '/api/auth/csrf'].includes(url)) return response({ token: 't' });
      if (['/api/auth/register', '/api/auth/login'].includes(url)) {
        sent.push(JSON.parse(options.body)); user = { id: 'a' }; return response(user);
      }
      return user && url === '/api/auth/me' ? response(user) : response({}, 401);
    }
  };
  c.window = c; vm.createContext(c);
  for (const name of ['store.js', 'api.js']) vm.runInContext(read('assets/js/' + name), c);
  await c.Api.ready;
  return { c, asked, sent };
}

const draft = content => ({ tabs: [{ id: 'd', type: 'doc', title: 'Решение', content }] });

/* Новый аккаунт создал тот же человек, который писал: вопрос «перенести?» только задерживал его перед разбором. */
test('После регистрации гостевые черновики переносятся без вопросов', async () => {
  const { c, asked, sent } = await guest();
  c.Store.saveSolution('t1', draft('Моё')); c.Store.saveSolution('t2', draft('Второе'));
  await c.Api.register('new@example.test', 'password123');
  assert.equal(asked.length, 0);
  assert.equal(c.Store.solution('t1').tabs[0].content, 'Моё');
  assert.equal(c.Store.solution('t2').tabs[0].content, 'Второе');
  assert.deepEqual(Object.keys(sent[0]).sort(), ['consent', 'email', 'password', 'terms'], 'Форма больше не требует имя');
});

/* На общем компьютере чужой черновик не должен попасть в аккаунт молча: переносим только отправленную задачу. */
test('При входе с отправленным решением переносится только оно, остальные не трогаем', async () => {
  const { c, asked } = await guest();
  c.Store.saveSolution('t1', draft('Отправляю')); c.Store.saveSolution('other', draft('Возможно, чужое'));
  c.Store.saveSubmitIntent('t1');
  await c.Api.login('me@example.test', 'password123');
  assert.equal(asked.length, 0);
  assert.equal(c.Store.solution('t1').tabs[0].content, 'Отправляю');
  assert.equal(c.Store.solution('other'), null);
  assert.equal(c.Store.submitIntent(), 't1', 'Страница задачи узнает, что решение нужно отправить');
});

/* Обычный вход без отправки: перенос возможен, но только с согласия человека. */
test('Без отправки вход спрашивает про черновики один раз и слушает отказ', async () => {
  const { c, asked } = await guest();
  c.Store.saveSolution('t1', draft('Чьё-то'));
  await c.Api.login('me@example.test', 'password123');
  assert.equal(asked.length, 1);
  assert.equal(c.Store.solution('t1'), null);
});

/* Потеря любой из двух версий без вопроса недопустима: это работа человека. */
test('Две версии одной задачи: выбирает человек, отказ сохраняет обе и отменяет отправку', async () => {
  for (const answer of [true, false, null]) {
    const local = new Map([['sa-trainer:v2:a', JSON.stringify({ solutions: { t1: { ...draft('Из аккаунта'), serverVersion: 4 } } })]]);
    const { c, asked } = await guest({ local, answer });
    c.Store.saveSolution('t1', draft('Написано сейчас')); c.Store.saveSubmitIntent('t1');
    await c.Api.login('me@example.test', 'password123');
    assert.equal(asked.length, 1);
    assert.equal(c.Store.solution('t1').tabs[0].content, answer ? 'Написано сейчас' : 'Из аккаунта');
    // Версия сервера сохраняется: страница задачи не спросит о том же второй раз.
    assert.equal(c.Store.solution('t1').serverVersion, 4);
    assert.equal(c.Store.submitIntent(), answer ? 't1' : null);
    if (!answer) { c.Store.setUser(null); assert.equal(c.Store.solution('t1').tabs[0].content, 'Написано сейчас'); }
  }
});

/* Отложенная отправка тратит бесплатный разбор: она не должна сработать позже или в чужом аккаунте. */
test('Намерение отправить истекает, снимается и не переходит другому аккаунту', async () => {
  const session = new Map();
  const { c } = await guest({ session });
  c.Store.saveSubmitIntent('t1');
  assert.equal(c.Store.submitIntent(), 't1');
  const saved = JSON.parse(session.get('sa-trainer:submit-intent'));
  session.set('sa-trainer:submit-intent', JSON.stringify({ ...saved, at: Date.now() - 31 * 60 * 1000 }));
  assert.equal(c.Store.submitIntent(), null, 'Прошло больше получаса');
  c.Store.setUser('a'); c.Store.saveSubmitIntent('t1');
  c.Store.setUser('b'); assert.equal(c.Store.submitIntent(), null, 'Вошёл другой человек');
  c.Store.setUser('a'); assert.equal(c.Store.submitIntent(), 't1');
  c.Store.clearSubmitIntent(); assert.equal(c.Store.submitIntent(), null);
});

/* Ссылка из письма или чата не должна уметь отправить решение: намерение не читается из адреса. */
test('Отправка после входа не управляется параметрами адреса', () => {
  assert.doesNotMatch(read('assets/js/task.js'), /AppUI\.qs\('(submit|send|auto)/);
  assert.match(read('assets/js/task.js'), /Store\.submitIntent\(\) === task\.id/);
});

/* Предупреждение о пустом решении бережёт бесплатный разбор: шаблон задачи не считается работой человека. */
test('Нетронутый шаблон считается пустым, свои слова и схемы — нет', async () => {
  const { c } = await guest();
  const diagram = 'flowchart TD\n  A[Клиент] --> B[Сервис]\n  B --> C[(База данных)]';
  const starter = [{ type: 'doc', content: '<h2>Контекст решения</h2>' }, { type: 'mermaid', content: diagram }];
  const plain = value => ({ ...value });
  assert.deepEqual(plain(c.Store.ownWork(starter, starter)), { words: 0, diagrams: 0 });
  assert.deepEqual(plain(c.Store.ownWork([
    { type: 'doc', content: '<h2>Контекст решения</h2><p>Таймаут&nbsp;чтения</p>' }, { type: 'mermaid', content: diagram + '\n  C --> D' }
  ], starter)), { words: 2, diagrams: 1 });
  assert.deepEqual(plain(c.Store.ownWork([{ type: 'doc', content: '' }])), { words: 0, diagrams: 0 });
});

/* На сайте висели цены 4 900 и 5 900 ₽ из демо-данных: файл едет в прод вместе со статикой. */
test('Демо-данные и страницы курсов не содержат цен', () => {
  for (const name of ['courses.html', 'course.html', ...['data-courses', 'course-demo', 'courses', 'course'].map(n => `assets/js/${n}.js`)]) {
    assert.doesNotMatch(read(name), /\b(price|oldPrice)\b|\d\s?₽|Оформить доступ/, name);
  }
});
