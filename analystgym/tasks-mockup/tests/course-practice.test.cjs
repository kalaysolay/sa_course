const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

function render(blocks) {
  const environment = { window: {}, location: { hash: '' }, URLSearchParams,
    AppUI: { esc: String }, AppMD: { renderRestricted: String },
    LessonRichContent: { render: content => content.source } };
  vm.runInNewContext(fs.readFileSync(path.join(__dirname, '../assets/js/course-lessons.js'), 'utf8'), environment);
  const host = { innerHTML: '', querySelectorAll: () => [] };
  environment.window.CourseLessons.renderDocument(host, { schemaVersion: 1, blocks }, 'practice', view => `course.html?view=${view}`);
  return host.innerHTML;
}

// Импортированные письменные упражнения должны быть доступны во вкладке практики вместе с файлами задания.
test('практика показывает письменные упражнения из своего раздела', () => {
  const html = render([
    { id: 'exercise', type: 'text', section: 'practice', content: { source: 'Разберите требования Compliance' } },
    { id: 'lecture', type: 'text', section: 'lecture', content: { source: 'Текст лекции' } }
  ]);
  assert.match(html, /Разберите требования Compliance/);
  assert.doesNotMatch(html, /В уроке нет практики|Текст лекции/);
});

// Лаборатория внутри лекции сохраняет переход к своему размещению; её не дублируем самостоятельным виджетом.
test('практика сохраняет ссылку на лабораторию внутри лекции', () => {
  const html = render([{ id: 'rest', type: 'lab.rest', section: 'lecture', rest: { title: 'Запросите заявку' } }]);
  assert.match(html, /Запросите заявку/);
  assert.match(html, /course.html\?view=lecture#placement-rest/);
});
