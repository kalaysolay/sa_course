import assert from 'node:assert/strict';
import { existsSync, readFileSync, writeFileSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const root = fileURLToPath(new URL('../', import.meta.url));
const target = path.join(root, 'output/M01/PROF-ANALYST-TYPES/glossary.md');
const readData = (file) => JSON.parse(readFileSync(path.join(root, file), 'utf8'));

const lessons = new Map(readData('course/curriculum.yaml').modules.flatMap((module) =>
  module.sections.flatMap((section) => section.topics.map((topic) => [
    topic.course_order, path.join(root, 'output', module.id, topic.id, 'lecture.md'),
  ])),
));

function lessonLink(number, label = `Урок ${number}`) {
  const file = lessons.get(number);
  assert.ok(file && existsSync(file), `В глоссарии указан неизвестный урок ${number}`);
  const href = path.relative(path.dirname(target), file).split(path.sep).join('/');
  return `[${label}](${href})`;
}

const lines = [
  '# Глоссарий курса и проекта Compliance',
  '',
  'В последней колонке указано первое упоминание в лекциях. Если подробное объяснение появляется позже, рядом дан урок с разбором.',
  '',
];
const names = new Set();

for (const [title, file] of [
  ['Термины курса', 'course/glossary.yaml'],
  ['Термины проекта Compliance', 'project/compliance/glossary.yaml'],
]) {
  lines.push(`## ${title}`, '');
  const sections = new Map();
  for (const entry of readData(file).terms) {
    const { term, section, aliases, definition, firstLesson, explainedIn, note } = entry;
    assert.ok(term?.trim() && section?.trim() && definition?.trim(), `Неполная статья в ${file}`);
    const name = term.toLocaleLowerCase('ru');
    assert.ok(!names.has(name), `Повтор термина «${term}»`);
    names.add(name);
    const first = lessonLink(firstLesson);
    if (explainedIn) assert.ok(firstLesson <= explainedIn, `Порядок уроков для «${term}»`);
    const pointers = explainedIn ? `${first} · разбор в ${lessonLink(explainedIn, `уроке ${explainedIn}`)}` : first;
    const variants = aliases?.length ? ` (${aliases.join(', ')})` : '';
    const details = note ? `${definition} ${note}` : definition;
    const cells = [`**${term}**${variants}`, details, pointers].map((cell) => cell.replaceAll('|', '\\|'));
    if (!sections.has(section)) sections.set(section, []);
    sections.get(section).push(`| ${cells.join(' | ')} |`);
  }
  for (const [heading, rows] of sections) {
    lines.push(`### ${heading}`, '', '| Термин | Значение | Уроки |', '| --- | --- | --- |', ...rows, '');
  }
}

const markdown = lines.join('\n');
const args = process.argv.slice(2);
assert.ok(args.length === 0 || (args.length === 1 && args[0] === '--check'),
  'Использование: node scripts/render-glossaries.mjs [--check]');

if (args[0] === '--check') {
  assert.equal(readFileSync(target, 'utf8').replaceAll('\r\n', '\n'), markdown,
    'Опубликованный глоссарий нужно обновить командой node scripts/render-glossaries.mjs');
} else {
  writeFileSync(target, markdown, 'utf8');
}
