/* ============================================================
   landing.js — главная страница
   ============================================================ */

(function () {
  const WEIGHT = { easy: 1, medium: 2, hard: 3 };
  const LEVEL_LINK = { easy: ['лёгкая', 'лёгкие', 'лёгких'], medium: ['средняя', 'средние', 'средних'], hard: ['сложная', 'сложные', 'сложных'] };
  const calm = window.matchMedia('(prefers-reduced-motion: reduce)').matches;

  /* ---------- заголовок: буквы падают и «качаются» под курсором ---------- */

  function pumpTitle(title) {
    let order = 0;
    const letters = [];
    title.querySelectorAll('span').forEach((line) => {
      const text = line.textContent;
      line.textContent = '';
      [...text].forEach((char) => {
        if (char === ' ') { line.append('\u00a0'); return; }
        const letter = document.createElement('i');
        letter.textContent = char;
        letter.style.setProperty('--n', order++);
        line.append(letter);
        letters.push({ node: letter, pump: 0, x: 0, y: 0 });
      });
    });

    let pointer = null;
    let frame = 0;
    const draw = () => {
      frame = 0;
      const radius = parseFloat(getComputedStyle(title).fontSize) * 1.15;
      letters.forEach((letter) => {
        const target = pointer ? Math.max(0, 1 - Math.hypot(pointer.x - letter.x, (pointer.y - letter.y) * 0.8) / radius) : 0;
        letter.pump += (target - letter.pump) * 0.22;
        if (letter.pump < 0.002) letter.pump = 0;
        letter.node.style.setProperty('--p', letter.pump.toFixed(3));
      });
      // Кадры нужны, только пока курсор на заголовке или буквы ещё сдуваются.
      if (pointer || letters.some((letter) => letter.pump)) frame = requestAnimationFrame(draw);
    };
    const move = (event) => {
      if (!pointer) letters.forEach((letter) => {
        letter.x = letter.node.offsetLeft + letter.node.offsetWidth / 2;
        letter.y = letter.node.offsetTop + letter.node.offsetHeight / 2;
      });
      const box = title.getBoundingClientRect();
      pointer = { x: event.clientX - box.left, y: event.clientY - box.top };
      if (!frame) frame = requestAnimationFrame(draw);
    };
    const leave = () => { pointer = null; };
    title.addEventListener('pointermove', move);
    title.addEventListener('pointerdown', move);
    title.addEventListener('pointerleave', leave);
    title.addEventListener('pointercancel', leave);
    title.addEventListener('pointerup', (event) => { if (event.pointerType !== 'mouse') leave(); });
  }

  /* ---------- аналитик со штангой ---------- */

  const lifter = window.PixelLifter(document.getElementById('lifter'));
  let level = 'easy';

  function paintLevel() {
    const tasks = Store.tasks().filter((task) => task.level === level);
    document.querySelectorAll('[data-lift]').forEach((button) => button.setAttribute('aria-pressed', String(button.dataset.lift === level)));
    // Пример и число берём из каталога: обещаем только то, что там есть.
    document.getElementById('liftExample').textContent = tasks.length ? `Например: ${tasks[0].title}` : '';
    const link = document.getElementById('liftLink');
    link.href = `catalog.html?level=${level}`;
    const forms = LEVEL_LINK[level];
    link.textContent = tasks.length
      ? `${tasks.length} ${AppUI.plural(tasks.length, forms)} ${AppUI.plural(tasks.length, ['задача', 'задачи', 'задач'])}`
      : 'Открыть задачи';
    lifter.set(WEIGHT[level]);
  }

  document.querySelectorAll('[data-lift]').forEach((button) => {
    button.addEventListener('click', () => {
      // Повторный выбор того же веса — ещё один подход.
      if (button.dataset.lift === level) { lifter.lift(); return; }
      level = button.dataset.lift;
      paintLevel();
    });
  });

  /* ---------- вопрос-разминка ---------- */

  document.querySelectorAll('[data-option]').forEach((button, index, options) => {
    button.addEventListener('click', () => {
      const right = button.dataset.option === 'right';
      options.forEach((option) => {
        option.disabled = true;
        if (option.dataset.option === 'right') option.classList.add('good');
      });
      if (!right) button.classList.add('bad');
      document.getElementById('quizWhy').textContent = (right ? 'Верно. ' : 'Не совсем. ')
        + 'Сервер узнаёт повтор по ключу и возвращает уже созданный заказ. Время ожидания сделает обрывы реже, но не спасёт от дубля, а GET не предназначен для создания.';
    });
  });

  if (!calm) pumpTitle(document.getElementById('heroTitle'));
  lifter.set(WEIGHT[level]);
  // Картинка сама читает тему страницы, но без движения её нужно перерисовать.
  new MutationObserver(() => lifter.redraw()).observe(document.documentElement, { attributeFilter: ['data-theme'] });

  /* ---------- данные каталога и аккаунта ---------- */

  function paintWelcome(stats) {
    const host = document.getElementById('welcomeBack');
    if (stats.assessment) {
      const weakest = stats.assessment.weakest;
      host.innerHTML = `
        <div class="welcome">
          <p>Ваш последний тест: ${stats.assessment.score} из 100.${weakest && weakest.pct < 70 ? ` Подтянуть: ${AppUI.esc(weakest.name)}.` : ''}</p>
          <a class="btn btn-sm" href="results.html">Открыть результат</a>
        </div>`;
    } else if (stats.reviewed) {
      host.innerHTML = `
        <div class="welcome">
          <p>С возвращением. Решений с разбором: ${stats.reviewed}.</p>
          <a class="btn btn-sm" href="catalog.html">Продолжить</a>
        </div>`;
    }
  }

  function paintCollections() {
    const tasks = Store.tasks();
    const collections = Store.dictionaries().collections
      .map((c) => ({ ...c, count: (c.taskIds || []).filter((id) => tasks.some((t) => t.id === id)).length }))
      .filter((c) => c.active !== false && c.count);
    document.getElementById('homeCollections').hidden = !collections.length;
    document.getElementById('landingCollections').innerHTML = collections.slice(0, 6).map((c) => `
      <a href="catalog.html?collection=${encodeURIComponent(c.id)}">
        <b>${AppUI.esc(c.name)}</b>
        <span>${AppUI.esc(c.tagline || '')}</span>
        <small>${c.count} ${AppUI.plural(c.count, ['задача', 'задачи', 'задач'])}</small>
      </a>`).join('');
  }

  document.addEventListener('DOMContentLoaded', async () => {
    if (window.Api) await Api.ready;
    AppUI.mountHeader('home');
    AppUI.mountFooter();

    document.querySelectorAll('[data-lift]').forEach((button) => {
      const hint = Store.level(button.dataset.lift)?.timeHint;
      if (hint) button.querySelector('[data-lift-time]').textContent = hint;
    });
    paintLevel();
    paintCollections();

    // Новичка ведём сразу в задачу, минуя каталог: первая лёгкая, которую он ещё не решал.
    const first = Store.tasks().find((task) => task.level === 'easy' && Store.status(task.id) !== 'reviewed');
    if (first) document.getElementById('firstTask').href = `task.html?id=${encodeURIComponent(first.id)}`;
    paintWelcome(Store.stats());

    /* --- цены: до подключения оплаты собираем заявки на пакет --- */
    document.querySelectorAll('[data-waitlist]').forEach((button) => {
      button.addEventListener('click', () => {
        if (window.Waitlist) {
          Waitlist.open(button.dataset.waitlist);
          return;
        }
        AppUI.modal({
          title: 'Форма недоступна',
          html: '<p>Не удалось загрузить форму заявки. Обновите страницу и попробуйте ещё раз. Заявка не отправлена.</p>'
        });
      });
    });

    // Шапка появляется после загрузки данных и сдвигает страницу: возвращаем к разделу из адреса.
    if (window.location.hash) document.getElementById(window.location.hash.slice(1))?.scrollIntoView();
  });
})();
