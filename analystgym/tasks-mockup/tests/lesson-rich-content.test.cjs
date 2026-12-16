const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const path = require('node:path');
const context = { URL }; context.window = context;
vm.createContext(context);
for (const name of ['md.js', 'lesson-rich-content.js']) vm.runInContext(fs.readFileSync(path.join(__dirname, '../assets/js', name), 'utf8'), context);
const rich = context.LessonRichContent;
const doc = content => ({ format: 'richtext', doc: { type: 'doc', content } });

test('Визуальный текст экранирует содержимое и игнорирует HTML, обработчики и небезопасные ссылки', () => {
  const html = rich.render(doc([{ type: 'paragraph', attrs: { onclick: 'bad()' }, content: [
    { type: 'text', text: '<img src=x onerror=bad()>', marks: [{ type: 'bold' }, { type: 'link', attrs: { href: 'javascript:bad()' } }] }
  ] }, { type: 'script', text: 'bad()' }]));
  assert.equal(html, '<p><strong>&lt;img src=x onerror=bad()&gt;</strong></p>');
});

test('Медиа использует только локальный assetId, подпись не становится HTML', () => {
  assert.equal(rich.node({ type: 'mediaImage', attrs: { assetId: 'https://external.test/x.png', alt: 'x' } }), '');
  const html = rich.node({ type: 'mediaImage', attrs: { assetId: '40000000-0000-4000-8000-000000000001', alt: 'Схема', caption: '<script>bad()</script>' } });
  assert.match(html, /src="\/api\/assets\/40000000-0000-4000-8000-000000000001\/content"/);
  assert.match(html, /&lt;script&gt;/);
  assert.ok(!html.includes('<script>'));
});

test('Режим диаграммы сохраняется при переносе изображения в визуальный текст', () => {
  const image = { assetId: '40000000-0000-4000-8000-000000000001', alt: 'HR → Compliance', presentation: 'diagram' };
  const fromEditor = rich.node(rich.legacy({ type: 'image', content: image }));
  assert.match(fromEditor, /class="course-media course-diagram"/);
  assert.match(fromEditor, /aria-label="Увеличить диаграмму" data-image-zoom/);
  assert.match(fromEditor, /alt="HR → Compliance"|alt="HR &rarr; Compliance"/);
  assert.doesNotMatch(rich.node({ type: 'mediaImage', attrs: { ...image, presentation: null } }), /data-image-zoom/);
});

test('Старый текст и таблицы открываются без потери строк, подписи и спецсимволов', () => {
  assert.match(rich.render({ format: 'markdown', source: '**Запрос**' }), /<strong>Запрос<\/strong>/);
  const legacy = rich.legacy({ type: 'table', content: { caption: 'Методы API', columns: ['Метод', 'Назначение'], rows: [['GET', '<получить>']] } });
  const html = rich.node(legacy);
  assert.match(html, /Методы API/); assert.match(html, /<th>.*Метод/); assert.match(html, /&lt;получить&gt;/);
});

test('Ссылки и таблицы отображаются с безопасными атрибутами и доступной прокруткой', () => {
  const html = rich.render(doc([{ type: 'paragraph', content: [{ type: 'text', text: 'API', marks: [{ type: 'link', attrs: { href: 'https://example.test/docs', target: '_self', onclick: 'bad()' } }] }] },
    { type: 'table', content: [{ type: 'tableRow', content: [{ type: 'tableCell', attrs: { colspan: 2, style: 'bad' }, content: [{ type: 'paragraph' }] }] }] }]));
  assert.match(html, /rel="noopener noreferrer"/); assert.match(html, /role="region"/); assert.match(html, /colspan="2"/); assert.ok(!html.includes('bad'));
});
