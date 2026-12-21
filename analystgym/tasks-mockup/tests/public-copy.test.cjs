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
test('Политика и оферта существуют, помечены черновиком и доступны из форм', () => {
  for (const name of ['privacy.html', 'terms.html']) {
    assert.match(visible(read(name)), /Черновик/);
    assert.ok(read('assets/js/ui.js').includes(`['${name}'`), name + ' в подвале');
    assert.ok(read('login.html').includes(`href="${name}"`), name + ' в регистрации');
  }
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
