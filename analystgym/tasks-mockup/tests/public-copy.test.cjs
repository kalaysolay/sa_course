/* Тексты публичных страниц: следы прототипа подрывают доверие и уже попадали на прод. */
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');

const root = path.join(__dirname, '..');
const read = file => fs.readFileSync(path.join(root, file), 'utf8');
/** Видимый текст: без скриптов, стилей, комментариев и разметки; content у meta тоже читают люди. */
const visible = html => [...html.matchAll(/<meta[^>]+content="([^"]*)"/g)].map(m => m[1]).join('\n') + html
  .replace(/<!--[\s\S]*?-->|<script[\s\S]*?<\/script>|<style[\s\S]*?<\/style>/g, ' ').replace(/<[^>]+>/g, ' ');

const PUBLIC = fs.readdirSync(root).filter(name => name.endsWith('.html') && !name.startsWith('admin'));
const PROTOTYPE = /макет|localStorage|прототип|заложен|статическ\S* демо|заглушк|при подключённ|эквайеринг/i;

test('На публичных страницах нет слов прототипа', () => {
  assert.ok(PUBLIC.length > 5);
  for (const name of PUBLIC) assert.doesNotMatch(visible(read(name)), PROTOTYPE, name);
});

/* Обещание «кнопка уже заложена» было в скриптах, а не в разметке: проверяем их отдельно. */
test('Скрипты входа и кабинета не показывают технические заметки', () => {
  for (const name of ['login', 'account', 'landing', 'results']) {
    assert.doesNotMatch(read(`assets/js/${name}.js`).replace(/\/\*[\s\S]*?\*\/|^\s*\/\/.*$/gm, ''), /макет|заложен|ключей/i, name);
  }
});

/* «черновик: localStorage» в подвале видел каждый посетитель. В макете без сервера подпись нужна. */
test('Технические подписи подвала остаются только в демо', () => {
  const footer = read('assets/js/ui.js').split('UI.mountFooter')[1].split('тосты')[0];
  for (const line of footer.split('\n').filter(l => /storageMode|Статическое демо|макет UX/.test(l))) {
    assert.match(line, /\$\{demo \?/, line.trim());
  }
});

/* Ссылки на документы вели в 401: проверяем, что страницы есть и доступны из подвала и форм. */
test('Документы есть на двух языках, одинаковы по структуре и доступны из форм', () => {
  const version = /version: "([\d-]+)"/.exec(read('../backend/app/src/main/resources/application.yml').split('\nlegal:')[1])[1];
  const shown = version.split('-').reverse().join('.');
  const count = (html, tag) => html.split(tag).length;
  for (const name of ['privacy', 'terms', 'consent']) {
    const ru = read(name + '.html'), kk = read(name + '-kk.html');
    for (const html of [ru, kk]) {
      // Дата на странице и редакция, которую пишет сервер, обязаны совпадать.
      assert.ok(html.includes(shown), name + ': дата редакции');
      // Плашка и незаполненные места живут вместе: нельзя снять одно и забыть другое.
      assert.equal(html.includes('legal-draft'), html.includes('<mark>'), name + ': плашка черновика');
    }
    for (const tag of ['<h2', '<p>', '<li>', '<tr>', '<mark>']) assert.equal(count(ru, tag), count(kk, tag), `${name}: ${tag}`);
    assert.ok(ru.includes(`href="${name}-kk.html"`) && kk.includes(`href="${name}.html"`), name + ': переключатель языка');
    assert.ok(read('login.html').includes(`href="${name}.html"`), name + ' в регистрации');
  }
  for (const name of ['privacy.html', 'terms.html']) assert.ok(read('assets/js/ui.js').includes(`['${name}'`), name + ' в подвале');
  // Согласие ставит человек: флажок не может быть отмечен заранее.
  for (const file of ['login.html', 'assets/js/waitlist.js']) {
    assert.match(read(file), /type="checkbox"/);
    assert.doesNotMatch(read(file), /type="checkbox"[^>]*checked/);
  }
});

/* Внутренние ссылки со всех публичных страниц ведут на существующие файлы и разделы. */
test('На публичных страницах нет битых внутренних ссылок', () => {
  const sources = [...PUBLIC, 'assets/js/ui.js', 'assets/js/landing.js', 'assets/js/login.js', 'assets/js/waitlist.js'];
  for (const name of sources) {
    for (const [, file, anchor] of read(name).matchAll(/['"]([a-z-]+\.html)(?:#([a-zA-Z-]+))?['"]/g)) {
      assert.ok(fs.existsSync(path.join(root, file)), `${name}: ${file}`);
      if (anchor && file === 'index.html') assert.ok(read(file).includes(`id="${anchor}"`), `${name}: ${file}#${anchor}`);
    }
  }
});
