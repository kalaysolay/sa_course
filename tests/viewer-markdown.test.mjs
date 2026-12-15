import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import vm from 'node:vm';

const source = fs.readFileSync(new URL('../viewer/public/app.js', import.meta.url), 'utf8');
const helpers = source.slice(source.indexOf('function escapeHtml('), source.indexOf('function parseTable('));
const context = vm.createContext({ state: { mode: 'server', root: 'output' } });
vm.runInContext(helpers, context);
const render = (text) => context.inlineMarkdown(text, 'lecture');

// Две звёздочки из SQL в одном абзаце раньше исчезали, а пояснение становилось курсивом.
test('SQL code keeps asterisks beside ordinary Markdown emphasis', () => {
  assert.equal(
    render('В `COUNT(*)` считаем строки, как и в `SELECT *`; **итог** и *пояснение*.'),
    'В <code>COUNT(*)</code> считаем строки, как и в <code>SELECT *</code>; <strong>итог</strong> и <em>пояснение</em>.'
  );
});

// Текст примера внутри code не должен превращаться в ссылку, картинку или HTML.
test('inline code preserves literal markup and escapes HTML', () => {
  assert.equal(
    render('`[пример](https://example.com) ![x](image.png) <script> **код**`'),
    '<code>[пример](https://example.com) ![x](image.png) &lt;script&gt; **код**</code>'
  );
});

// Обычные ссылки и выделение вокруг фрагмента кода продолжают работать.
test('links and emphasis still work around protected code', () => {
  assert.equal(
    render('**Функция `COUNT(*)`**: [источник](https://example.com).'),
    '<strong>Функция <code>COUNT(*)</code></strong>: <a href="https://example.com" target="_blank" rel="noreferrer">источник</a>.'
  );
});

// Вложения разных типов должны открываться относительно документа, а не корня вьюера.
test('relative SQL and other lesson attachments use the asset endpoint', () => {
  for (const href of ['assets/having-data.sql', 'assets/data.csv', 'answers.md', '../notes.txt']) {
    assert.equal(
      context.inlineMarkdown(`[материал](${href})`, 'M08/SQL-HAVING/lecture.md'),
      `<a href="/api/asset?base=M08%2FSQL-HAVING%2Flecture.md&amp;href=${encodeURIComponent(href)}&amp;root=output" target="_blank" rel="noreferrer">материал</a>`
    );
  }
});

// Учебный skill скачивается с исходным именем, обычные Markdown-ссылки открываются как раньше.
test('lesson skill link downloads SKILL.md from its package', () => {
  const href = 'assets/review-compliance-fragments/SKILL.md';
  assert.equal(
    context.inlineMarkdown(`[Скачать SKILL.md](${href})`, 'M10/AI-REVIEW-SKILL/exercises.md'),
    `<a href="/api/asset?base=M10%2FAI-REVIEW-SKILL%2Fexercises.md&amp;href=${encodeURIComponent(href)}&amp;root=output" download="SKILL.md">Скачать SKILL.md</a>`
  );
});

// Внешние адреса, абсолютные пути и ссылки с якорем/запросом сохраняют прежнюю маршрутизацию.
test('external URLs, absolute paths, anchors and query links stay unchanged', () => {
  for (const href of [
    'https://example.com/data.sql',
    'mailto:author@example.com',
    '//example.com/data.sql',
    '/downloads/data.sql',
    '#checklist',
    '?view=source',
    'answers.md#task-1',
    'data.sql?download=1'
  ]) {
    assert.equal(
      render(`[ссылка](${href})`),
      `<a href="${href}" target="_blank" rel="noreferrer">ссылка</a>`
    );
  }
});

// Запрещённая схема не должна превращаться в ссылку на файл после расширения типов вложений.
test('unsafe URL schemes remain blocked', () => {
  assert.equal(
    render('[ссылка](javascript:alert)'),
    '<a href="#" target="_blank" rel="noreferrer">ссылка</a>'
  );
});

// При прямом открытии index.html SQL берётся из выбранной папки через Blob URL.
test('relative SQL attachment resolves from selected files in local mode', () => {
  const sqlFile = { name: 'having-data.sql' };
  const localContext = vm.createContext({
    state: {
      mode: 'files',
      files: new Map([['M08/SQL-HAVING/assets/having-data.sql', sqlFile]]),
      assetUrls: new Map()
    },
    URL: {
      createObjectURL(file) {
        assert.equal(file, sqlFile);
        return 'blob:lesson-sql';
      }
    }
  });
  vm.runInContext(helpers, localContext);
  assert.equal(
    localContext.inlineMarkdown('[SQL](assets/having-data.sql)', 'M08/SQL-HAVING/lecture.md'),
    '<a href="blob:lesson-sql" target="_blank" rel="noreferrer">SQL</a>'
  );
});
