// Изолированный стенд редактора: реальные страницы и API-клиент, данные только в памяти.
// Запуск: node tests/lesson-editor-server.mjs; не входит в JAR (tests/** исключены).
import http from 'node:http';
import fs from 'node:fs/promises';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { randomUUID } from 'node:crypto';
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const port = Number(process.env.LESSON_EDITOR_QA_PORT || 5199);
const courseId = '10000000-0000-4000-8000-000000000001';
const lessonId = '20000000-0000-4000-8000-000000000001';
const textId = '30000000-0000-4000-8000-000000000001';
const course = { id: courseId, title: 'Системный анализ · Практический курс', version: 1,
  modules: [{ id: 'module-1', title: 'Основы работы с API', lessons: [{ id: lessonId, title: 'Как устроен HTTP-запрос', objective: 'Разбираем запрос по частям', durationMinutes: 15 }] }] };
let document = { schemaVersion: 1, lessonId, blocks: [
  { id: textId, type: 'text', section: 'lecture', content: { format: 'markdown', source: '## От вопроса к запросу\n\nКаждый раз, когда вы открываете страницу, браузер отправляет **HTTP-запрос**. Сервер читает его и возвращает ответ.\n\nВ этом уроке разберём, из чего состоит запрос и как проверить его в учебном API.\n\n### Три части запроса\n\n- Метод — что мы хотим сделать\n- Адрес — с каким ресурсом работаем\n- Тело — какие данные передаём' } },
  { id: '30000000-0000-4000-8000-000000000002', type: 'callout', section: 'lecture', content: { style: 'tip', text: 'Начните с GET: этот метод позволяет посмотреть данные перед изменением.' } },
  { id: '30000000-0000-4000-8000-000000000003', type: 'table', section: 'lecture', content: { columns: ['Метод', 'Назначение'], rows: [['GET', 'Получить данные'], ['POST', 'Создать запись']] } }
] };
// Начальный пример нового UX: таблица и акцент находятся в одном текстовом редакторе.
const textNode = text => ({ type: 'text', text });
const paragraph = text => ({ type: 'paragraph', content: [textNode(text)] });
document.blocks = [{ id: textId, type: 'text', section: 'lecture', content: { format: 'richtext', doc: { type: 'doc', content: [
  { type: 'heading', attrs: { level: 2 }, content: [textNode('От вопроса к запросу')] },
  { type: 'paragraph', content: [textNode('Каждый раз, когда вы открываете страницу, браузер отправляет '),
    { ...textNode('HTTP-запрос'), marks: [{ type: 'bold' }] }, textNode('. Сервер читает его и возвращает ответ.')] },
  paragraph('В этом уроке разберём, из чего состоит запрос и как проверить его в учебном API.'),
  { type: 'callout', attrs: { style: 'tip' }, content: [paragraph('Начните с GET: этот метод позволяет посмотреть данные перед изменением.')] },
  { type: 'heading', attrs: { level: 3 }, content: [textNode('Выбираем метод')] },
  { type: 'table', content: [
    { type: 'tableRow', content: ['Метод', 'Назначение'].map(text => ({ type: 'tableHeader', content: [paragraph(text)] })) },
    ...[['GET', 'Получить данные'], ['POST', 'Создать запись']].map(row => ({ type: 'tableRow', content: row.map(text => ({ type: 'tableCell', content: [paragraph(text)] })) }))
  ] }, paragraph('Теперь попробуйте отправить запрос в практическом задании.')
] } } }];
const fixtures = new Map(), assets = new Map();
const mime = { '.html': 'text/html; charset=utf-8', '.js': 'text/javascript; charset=utf-8', '.css': 'text/css; charset=utf-8', '.png': 'image/png', '.svg': 'image/svg+xml', '.woff2': 'font/woff2' };
http.createServer(async (req, res) => {
  const url = new URL(req.url, 'http://localhost');
  const json = (body, status = 200) => { res.writeHead(status, { 'Content-Type': 'application/json', 'Cache-Control': 'no-store' }); res.end(JSON.stringify(body)); };
  try {
    const chunks = []; for await (const chunk of req) chunks.push(chunk);
    const raw = Buffer.concat(chunks), payload = req.headers['content-type']?.includes('application/json') && raw.length ? JSON.parse(raw) : {};
    const route = url.pathname;
    if (route === '/api/health') return json({ status: 'UP' });
    if (route === '/api/auth/me') return json({ id: 'qa-methodist', role: 'METHODIST', name: 'Автор курса', email: 'editor@example.test' });
    if (route === '/api/auth/csrf') return json({ token: 'qa' });
    if (route === '/api/tasks') return json([]);
    if (route === '/api/dictionaries') return json({ levels: [], tags: [] });
    if (route.startsWith('/api/') && /catalog|taxonomy|domains|skills|collections|progress|attempts/.test(route)) return json([]);
    if (route === `/api/admin/courses/${courseId}/draft`) return json(course);
    if (route === `/api/admin/courses/${courseId}/lessons/${lessonId}/document`) {
      if (req.method === 'PUT') {
        if (payload.expectedVersion !== course.version) return json({ error: { message: 'Версия изменилась' } }, 409);
        document = payload.document; course.version++;
      }
      return json({ version: course.version, document });
    }
    if (route === '/api/admin/activities') return json([]);
    if (route === '/api/admin/courses') return json([course]);
    if (route === '/api/assets/uploads') {
      const boundary = req.headers['content-type']?.match(/boundary=(.+)$/)?.[1];
      const parts = raw.toString('latin1').split('--' + boundary);
      const part = parts.find(value => value.includes('filename='));
      if (!part) return json({ error: { message: 'Файл не найден' } }, 400);
      const [headers, ...data] = part.split('\r\n\r\n');
      const content = Buffer.from(data.join('\r\n\r\n').replace(/\r\n$/, ''), 'latin1');
      const id = randomUUID(); assets.set(id, { content, type: headers.match(/Content-Type: ([^\r\n]+)/i)?.[1] || 'image/png' });
      return json({ id, state: 'ready' });
    }
    if (/^\/api\/assets\/.+\/content$/.test(route)) {
      const data = assets.get(route.split('/')[3]);
      res.writeHead(data ? 200 : 404, { 'Content-Type': data?.type || 'text/plain' }); res.end(data?.content || 'Missing media'); return;
    }
    if (route.startsWith('/api/admin/fixtures')) {
      const id = route.split('/')[4];
      if (!id && req.method === 'GET') return json([...fixtures.values()].filter(value => !url.searchParams.has('kind') || url.searchParams.get('kind') === value.kind));
      if (!id && req.method === 'POST') { const item = { id: randomUUID(), ...payload, version: 1 }; fixtures.set(item.id, item); return json(item); }
      const item = fixtures.get(id);
      if (!item) return json({}, 404);
      if (req.method === 'PUT') { Object.assign(item, payload); item.version++; }
      if (route.endsWith('/revisions') && req.method === 'POST') { item.latestRevisionId = randomUUID(); return json({ id: item.latestRevisionId }); }
      return json(item);
    }
    if (route.startsWith('/api/')) return json({ error: { message: 'Endpoint unavailable in editor QA' } }, 404);
    const file = path.resolve(root, '.' + (route === '/' ? '/admin-courses.html' : route));
    if (!file.startsWith(root + path.sep)) { res.writeHead(403); res.end(); return; }
    const data = await fs.readFile(file);
    res.writeHead(200, { 'Content-Type': mime[path.extname(file)] || 'application/octet-stream', 'Cache-Control': 'no-store' }); res.end(data);
  } catch (error) { json({ error: { message: error.code === 'ENOENT' ? 'Not found' : error.message } }, error.code === 'ENOENT' ? 404 : 500); }
}).listen(port, '127.0.0.1', () => console.log(`Editor QA: http://127.0.0.1:${port}/admin-courses.html?id=${courseId}&lesson=${lessonId}`));
