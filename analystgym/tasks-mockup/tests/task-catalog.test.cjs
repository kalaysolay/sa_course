/* Каталог задач: целостность данных и паритет макета с миграцией, которая попадает в базу. */
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

const root = path.join(__dirname, '..');
/** Каталог может меняться вместе с новой миграцией: тогда здесь меняется её имя. */
const MIGRATION = path.join(root, '../backend/shared/persistence/src/main/resources/db/migration/V38__task_catalog_fixes.sql');

const context = {};
context.window = context;
vm.createContext(context);
for (const name of ['data-core', 'data-tasks-1', 'data-tasks-2', 'data-tasks-3']) {
  vm.runInContext(fs.readFileSync(path.join(root, `assets/js/${name}.js`), 'utf8'), context);
}
// Копия нужна из-за разных прототипов: объекты созданы в другом контексте.
const { tasks, tags, levels, collections } = JSON.parse(JSON.stringify(context.SA_DATA));
const sql = fs.readFileSync(MIGRATION, 'utf8');
const fromSql = tag => JSON.parse(sql.split(`$${tag}$`)[1]);

test('Задачи ссылаются только на существующие уровни и метки, подборки — на существующие задачи', () => {
  const ids = tasks.map(task => task.id);
  assert.equal(new Set(ids).size, ids.length, 'id задач не повторяются');
  for (const task of tasks) {
    assert.ok(levels.some(level => level.id === task.level), `${task.id}: уровень ${task.level}`);
    for (const id of task.tags) assert.ok(tags.some(tag => tag.id === id && tag.active), `${task.id}: метка ${id}`);
  }
  for (const collection of collections) {
    for (const id of collection.taskIds) assert.ok(ids.includes(id), `${collection.id}: задача ${id}`);
  }
  for (const id of ids) assert.ok(collections.some(item => item.taskIds.includes(id)), `${id} есть хотя бы в одной подборке`);
});

test('Время задачи укладывается в обещание её уровня', () => {
  for (const task of tasks) {
    const [min, max] = levels.find(level => level.id === task.level).timeHint.match(/\d+/g).map(Number);
    assert.ok(task.timeMin >= min && task.timeMin <= max, `${task.id}: ${task.timeMin} мин при уровне ${task.level}`);
  }
});

test('У каждой задачи есть всё для публикации и проверки', () => {
  for (const task of tasks) {
    const { brief, goal, deliverables } = task.statement;
    assert.ok(brief && goal && deliverables.length, `${task.id}: условие`);
    assert.ok(task.starterTabs.length && task.hints.length && task.interviewQuestions.length, `${task.id}: материалы`);
    for (const tab of task.starterTabs) assert.match(tab.type, /^(doc|plantuml|mermaid)$/, task.id);
    assert.ok(task.authorSolution.doc, `${task.id}: эталон`);
    assert.equal(new Set(task.rubric.map(item => item.id)).size, task.rubric.length, `${task.id}: id критериев`);
    for (const item of task.rubric) {
      assert.ok(item.title && item.why && item.keywords.length >= 2, `${task.id}: критерий ${item.id}`);
      assert.match(item.focus, /^(sa|arch)$/, `${task.id}: ${item.id}`);
      assert.match(item.weight, /^(high|mid|low)$/, `${task.id}: ${item.id}`);
    }
  }
});

test('Миграция содержит те же задачи, что и макет', () => {
  const expected = tasks.map(task => ({
    id: task.id, title: task.title, level_id: task.level, tags: task.tags, time_min: task.timeMin,
    statement: task.statement, starter_tabs: task.starterTabs,
    rubric: task.rubric.map(item => ({
      id: item.id, title: item.title, weight: item.weight, weightValue: item.weightValue ?? null,
      focus: item.focus, keywords: item.keywords, why: item.why, critical: Boolean(item.critical)
    })),
    hints: task.hints, interview_questions: task.interviewQuestions, author_solution: task.authorSolution
  }));
  assert.deepEqual(fromSql('tasks'), expected);
});

test('Миграция содержит тот же состав изменённых подборок', () => {
  const rows = fromSql('collections');
  assert.ok(rows.length);
  for (const row of rows) {
    const { tagline, description, audience, taskIds } = collections.find(item => item.id === row.id);
    assert.deepEqual(row, { id: row.id, tagline, description, audience, task_ids: taskIds });
  }
});
