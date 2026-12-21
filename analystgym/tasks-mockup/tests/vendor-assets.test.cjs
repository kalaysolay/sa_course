/* Библиотеки диаграмм: загрузка по требованию и вечный кеш по хешу в адресе. */
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const crypto = require('node:crypto');

const root = path.join(__dirname, '..');
const read = file => fs.readFileSync(path.join(root, file), 'utf8');

/** Хеш не зависит от окончаний строк: Git на Windows и сборка в Linux дают один адрес. */
const version = file => crypto.createHash('sha256')
  .update(read('assets/vendor/' + file).replace(/\r\n/g, '\n')).digest('hex').slice(0, 12);

/** ui.js в минимальном окружении: добавленные <script> собираем и «загружаем» вручную. */
function setup() {
  const scripts = [];
  const c = { console, setTimeout, clearTimeout, URL,
    document: {
      addEventListener() {}, documentElement: { dataset: {}, setAttribute() {}, getAttribute() {} },
      querySelectorAll: () => [], querySelector: () => null,
      createElement: () => ({ remove() { this.removed = true; } }),
      head: { appendChild: node => scripts.push(node) }
    },
    localStorage: { getItem: () => null, setItem() {} },
    addEventListener() {}, location: { href: 'http://localhost/', search: '' }
  };
  c.window = c;
  vm.createContext(c);
  vm.runInContext(read('assets/js/ui.js'), c);
  return { c, scripts, box: () => ({ dataset: {}, innerHTML: '' }) };
}
const tick = () => new Promise(resolve => setImmediate(resolve));

/* Сервер отдаёт vendor с immutable на год. Если файл обновить, а ?v= забыть,
   пользователи останутся на старой библиотеке, и исправить это с сервера нельзя. */
test('Каждая ссылка на vendor содержит хеш текущего файла', () => {
  const pages = fs.readdirSync(root).filter(name => name.endsWith('.html'));
  const refs = pages.flatMap(name => [...read(name).matchAll(/assets\/vendor\/([\w.-]+)(?:\?v=(\w+))?/g)]);
  const lazy = [...read('assets/js/ui.js').matchAll(/'([\w.-]+\.js)\?v=(\w+)'/g)];
  assert.equal(lazy.length, 3, 'в ui.js описаны Mermaid, PlantUML и Viz');
  for (const [, file, v] of [...refs, ...lazy]) assert.equal(v, version(file), `обновите ?v= для ${file}`);
});

/* Именно подключение в <head>/<body> давало 12 МБ на каждое открытие задачи. */
test('Страницы не подключают библиотеки диаграмм заранее', () => {
  for (const name of fs.readdirSync(root).filter(file => file.endsWith('.html'))) {
    assert.doesNotMatch(read(name), /<script[^>]+(mermaid|plantuml|viz-global)/, name);
  }
});

test('Пустая схема ничего не качает, первая непустая качает только свой формат и один раз', async () => {
  const { c, scripts, box } = setup();
  await c.AppUI.renderDiagram(box(), 'mermaid', '  ');
  assert.equal(scripts.length, 0);
  const first = box(), second = box();
  const renders = [c.AppUI.renderDiagram(first, 'mermaid', 'A'), c.AppUI.renderDiagram(second, 'mermaid', 'B')];
  assert.match(first.innerHTML, /Загружаем построитель схем/);
  assert.equal(scripts.length, 1);
  assert.match(scripts[0].src, /mermaid\.min\.js\?v=/);
  c.mermaid = { initialize() {}, render: async (id, text) => ({ svg: `<svg>${text}</svg>` }) };
  scripts[0].onload();
  await Promise.all(renders);
  assert.equal(first.innerHTML, '<svg>A</svg>');
  assert.equal(second.innerHTML, '<svg>B</svg>');
});

/* PlantUML зовёт Graphviz из Viz.js: порядок выполнения важен для схем классов и компонентов. */
test('PlantUML грузится после Viz и рендерит схему', async () => {
  const { c, scripts, box } = setup();
  const host = box();
  const render = c.AppUI.renderDiagram(host, 'plantuml', '@startuml\n@enduml');
  assert.deepEqual(scripts.map(s => s.src.match(/vendor\/([\w-]+)/)[1]), ['viz-global', 'plantuml']);
  assert.ok(scripts.every(s => s.async === false));
  c.PlantUMLCore = { renderToString: (lines, ok) => ok('<svg>puml</svg>') };
  scripts.forEach(s => s.onload());
  await render;
  assert.equal(host.innerHTML, '<svg>puml</svg>');
});

test('После сбоя сети видна понятная ошибка, а повтор снова загружает библиотеку', async () => {
  const { c, scripts, box } = setup();
  const host = box();
  const failed = c.AppUI.renderDiagram(host, 'mermaid', 'A');
  scripts[0].onerror();
  await failed;
  assert.match(host.innerHTML, /Не удалось загрузить построитель схем/);
  const retry = c.AppUI.renderDiagram(host, 'mermaid', 'A');
  assert.equal(scripts.length, 2);
  c.mermaid = { initialize() {}, render: async () => ({ svg: '<svg>ok</svg>' }) };
  scripts[1].onload();
  await retry;
  assert.equal(host.innerHTML, '<svg>ok</svg>');
});

/* Пока качаются мегабайты, пользователь дописывает схему: старый рендер не должен затереть новый. */
test('Поздний результат старого текста не заменяет свежую схему', async () => {
  const { c, box } = setup();
  const waiting = {};
  c.mermaid = { initialize() {}, render: (id, text) => new Promise(resolve => { waiting[text] = () => resolve({ svg: text }); }) };
  const host = box();
  const old = c.AppUI.renderDiagram(host, 'mermaid', 'старая');
  const fresh = c.AppUI.renderDiagram(host, 'mermaid', 'новая');
  await tick();
  waiting['новая'](); await fresh;
  waiting['старая'](); await old;
  assert.equal(host.innerHTML, 'новая');
});
