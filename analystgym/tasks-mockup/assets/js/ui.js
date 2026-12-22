/* ============================================================
   ui.js — общий слой: шапка, подвал, модалки, тосты, диаграммы
   ============================================================ */

(function () {

  const UI = {};

  /* ---------- мелочи ---------- */

  UI.esc = function (value) {
    return String(value == null ? '' : value)
      .replace(/&/g, '&amp;')
      .replace(/</g, '&lt;')
      .replace(/>/g, '&gt;')
      .replace(/"/g, '&quot;')
      .replace(/'/g, '&#39;');
  };

  UI.qs = function (name) {
    return new URLSearchParams(window.location.search).get(name);
  };

  UI.plural = function (count, forms) {
    const n = Math.abs(Number(count)) % 100;
    const n1 = n % 10;
    if (n > 10 && n < 20) return forms[2];
    if (n1 > 1 && n1 < 5) return forms[1];
    if (n1 === 1) return forms[0];
    return forms[2];
  };

  UI.debounce = function (fn, ms) {
    let timer = null;
    return function () {
      const args = arguments;
      clearTimeout(timer);
      timer = setTimeout(() => fn.apply(null, args), ms || 250);
    };
  };

  /* ---------- тема оформления (серая IDE / светлая) ---------- */

  const THEMES = [
    { id: 'gray', name: 'Серая · IDE' },
    { id: 'light', name: 'Светлая' }
  ];

  function themeName(id) {
    const found = THEMES.find((t) => t.id === id);
    return found ? found.name : THEMES[0].name;
  }

  UI.theme = function () {
    try {
      const saved = localStorage.getItem('sa-trainer:theme');
      // Прежнюю тёмную тему и неизвестные значения заменяем серой IDE.
      if (saved === 'light') return saved;
      return 'gray';
    } catch (error) {
      // Без localStorage сохраняем текущую тему страницы до перезагрузки.
      const attr = document.documentElement.dataset.theme;
      if (attr === 'light') return attr;
      return 'gray';
    }
  };

  UI.setTheme = function (mode) {
    const value = mode === 'light' ? 'light' : 'gray';
    document.documentElement.setAttribute('data-theme', value);
    try {
      localStorage.setItem('sa-trainer:theme', value);
    } catch (error) {
      /* приватный режим: тема живёт до перезагрузки */
    }
    document.querySelectorAll('[data-theme-toggle]').forEach((button) => {
      const label = button.querySelector('[data-theme-label]');
      if (label) label.textContent = themeName(value);
      if (button.hasAttribute('data-theme-switch')) {
        const next = value === 'light' ? 'серую тему (IDE)' : 'светлую тему';
        button.title = `Включить ${next}`;
        button.setAttribute('aria-label', button.title);
      } else {
        button.title = `Оформление: ${themeName(value)}. Нажмите, чтобы выбрать`;
      }
    });
  };

  UI.initTheme = function () {
    UI.setTheme(UI.theme());
  };

  UI.themeMenu = function (anchor) {
    const current = UI.theme();
    UI.menu(anchor, THEMES.map((item) => ({
      id: item.id,
      label: `${item.id === current ? '●' : '○'}  ${item.name}`,
      onSelect: () => UI.setTheme(item.id)
    })));
  };

  UI.timeAgo = function (iso) {
    const then = new Date(iso).getTime();
    if (!then) return '';
    const diff = Math.max(0, Date.now() - then);
    const min = Math.floor(diff / 60000);
    if (min < 1) return 'только что';
    if (min < 60) return `${min} ${UI.plural(min, ['минуту', 'минуты', 'минут'])} назад`;
    const hours = Math.floor(min / 60);
    if (hours < 24) return `${hours} ${UI.plural(hours, ['час', 'часа', 'часов'])} назад`;
    const days = Math.floor(hours / 24);
    if (days < 30) return `${days} ${UI.plural(days, ['день', 'дня', 'дней'])} назад`;
    return new Date(iso).toLocaleDateString('ru-RU');
  };

  UI.dateTime = function (iso) {
    const date = new Date(iso);
    if (Number.isNaN(date.getTime())) return '';
    return date.toLocaleString('ru-RU', { day: '2-digit', month: 'short', hour: '2-digit', minute: '2-digit' });
  };

  UI.levelBadge = function (levelId, level = window.Store.level(levelId)) {
    return `<span class="level ${UI.esc(level.cssClass || '')}">${UI.esc(level.name)}</span>`;
  };

  UI.levelPill = function (levelId) {
    const level = window.Store.level(levelId);
    return `<span class="level-pill ${UI.esc(level.cssClass || '')}">${UI.esc(level.name)}</span>`;
  };

  UI.tagChips = function (tagIds, limit) {
    const ids = (tagIds || []).slice(0, limit || 99);
    return ids.map((id) => {
      const tag = window.Store.tag(id);
      return `<span class="chip">${UI.esc(tag.name)}</span>`;
    }).join('');
  };

  UI.statusMeta = {
    new: { label: 'Не начато', icon: '', state: 'new' },
    draft: { label: 'Черновик', icon: '✎', state: 'draft' },
    review: { label: 'На ревью', icon: '◷', state: 'review' },
    reviewed: { label: 'Ревью получено', icon: '✓', state: 'done' }
  };

  /* ---------- шапка и подвал ---------- */

  /* ---------- логотип ---------- */

  /* Единое лого во всех шапках/подвалах. Если файла assets/logo.png
     нет — вместо картинки аккуратно встаёт текстовая плашка SA. */
  UI.logoImg = function () {
    return '<img class="brand-logo" src="./assets/logo.png" alt="AnalystGym" data-logo>';
  };

  UI.bindLogos = function (root) {
    const scope = root || document;
    scope.querySelectorAll('img[data-logo]').forEach((img) => {
      const swap = () => {
        const stub = document.createElement('span');
        stub.className = 'brand-mark';
        stub.textContent = 'SA';
        img.replaceWith(stub);
      };
      if (img.complete && img.naturalWidth === 0) swap();
      else img.addEventListener('error', swap);
    });
  };

  /* ---------- шапка и подвал (навигация — отдельно под каждый продукт) ---------- */

  const NAV_PRACTICE = [
    { href: 'catalog.html', label: 'Задачи', id: 'catalog' },
    { href: 'collections.html', label: 'Подборки', id: 'collections' },
    { label: 'Курсы', id: 'courses', href: 'courses.html' },
    { href: 'index.html#how', label: 'Как это работает', id: 'how' },
    { href: 'index.html#pricing', label: 'Цены', id: 'pricing' }
  ];

  const NAV_COURSE = [
    { label: 'Курсы', id: 'courses', href: 'courses.html' }
  ];

  /* Куда вернуть после входа: на ту же страницу. С главной и страницы входа — в кабинет, как раньше. */
  function returnPage() {
    const page = String(window.location.pathname || '').split('/').pop();
    if (!/^[a-z0-9-]+\.html$/.test(page) || ['index.html', 'login.html', 'account.html'].includes(page)) return '';
    return encodeURIComponent(page + (window.location.search || ''));
  }

  /* Вход/кабинет в шапке: гостю — текстовые ссылки (кнопка здесь одна —
     «К задачам», иначе два одинаковых primary рядом), своему — имя и выход.
     Api подтягивается асинхронно (ready), поэтому рисуем дважды: сразу
     гостевой вариант и повторно после ready (без сервера останется гость). */
  function paintAuthSlot(mount) {
    const slot = mount.querySelector('[data-auth-slot]');
    if (!slot) return;
    const paint = () => {
      const target = mount.querySelector('[data-auth-slot]');
      if (!target) return;
      const user = window.Api ? Api.user : null;
      if (!user) {
        const next = returnPage();
        target.innerHTML = `
          <a class="link-btn" href="login.html${next ? '?next=' + next : ''}">Войти</a>
          <a class="link-btn" href="login.html?mode=register${next ? '&next=' + next : ''}">Регистрация</a>`;
        return;
      }
      const short = String(user.name || user.email || 'Кабинет').split(' ')[0];
      target.innerHTML = `
        <a class="link-btn" href="account.html" title="${UI.esc(user.email || '')}">${UI.esc(short)}</a>
        <button class="link-btn" type="button" data-logout>Выйти</button>`;
      const out = target.querySelector('[data-logout]');
      if (out) out.addEventListener('click', async () => {
        try { await Api.logout(); }
        catch (error) { UI.toast('Не удалось завершить сессию. Повторите выход.', 'bad'); return; }
        window.location.reload();
      });
    };
    paint();
    if (window.Api && Api.ready && typeof Api.ready.then === 'function') {
      Api.ready.then(paint).catch(paint);
    }
    window.addEventListener('ag:auth-changed', paint);
    window.addEventListener('ag:session-expired', paint);
  }

  UI.mountHeader = function (active, product) {
    const mount = document.getElementById('siteHeader');
    if (!mount) return;
    UI.initTheme();
    const isCourse = product === 'course';
    const nav = isCourse ? NAV_COURSE : NAV_PRACTICE;
    const stats = window.Store.stats();
    const levelName = stats.assessment ? stats.assessment.grade.name : null;

    mount.className = 'site-header';
    mount.innerHTML = `
      <div class="wrap wrap-wide">
        <a class="brand" href="index.html" title="AnalystGym — на главную">
          ${UI.logoImg()}
          <span>Analyst<span style="color:var(--accent)">Gym</span></span>
          <span class="brand-sub hidden-mobile">${isCourse ? 'курсы для аналитиков' : 'тренажёр собеседований'}</span>
        </a>
        <button class="icon-btn burger" id="burgerBtn" type="button" aria-label="Меню" aria-expanded="false">☰</button>
        <nav class="main-nav" aria-label="Основная навигация">
          ${nav.map((item) => item.comingSoon
            ? `<span class="nav-coming-soon">${UI.esc(item.label)} <small>Скоро</small></span>`
            : `<a href="${item.href}" ${item.id === active ? 'aria-current="page"' : ''}>${UI.esc(item.label)}</a>`).join('')}
        </nav>
        <div class="header-actions">
          <button class="icon-btn theme-toggle" type="button" data-theme-toggle data-theme-switch aria-label="Включить светлую тему" title="Включить светлую тему">
            <svg class="theme-sun" width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" aria-hidden="true"><circle cx="12" cy="12" r="4"/><path d="M12 2v2m0 16v2M2 12h2m16 0h2M4.93 4.93l1.41 1.41m11.32 11.32 1.41 1.41M4.93 19.07l1.41-1.41M17.66 6.34l1.41-1.41"/></svg>
            <svg class="theme-moon" width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M20.9 13A9 9 0 0 1 11 3.1 9 9 0 1 0 20.9 13Z"/></svg>
          </button>
          <span data-auth-slot style="display:contents"></span>
          ${!isCourse && (stats.reviewed || stats.assessment) ? `
            <div class="progress-chip" title="Ваш прогресс">
              <span class="avatar">Я</span>
              <span>
                ${levelName ? `знания: <b>${UI.esc(levelName)}</b>` : `решено <b>${stats.reviewed}</b>`}
              </span>
            </div>` : ''}
          ${isCourse
            ? '<a class="btn btn-primary btn-sm" href="index.html">Онлайн-тренажёр</a>'
            : ''}
        </div>
      </div>`;
    paintAuthSlot(mount);
    mount.querySelector('[data-theme-switch]').addEventListener('click', () => {
      UI.setTheme(UI.theme() === 'light' ? 'gray' : 'light');
    });
    if (window.Api && Api.catalogError && !document.getElementById('catalogError')) {
      const banner = document.createElement('div');
      banner.id = 'catalogError';
      banner.className = 'wrap info-box';
      banner.setAttribute('role', 'alert');
      banner.innerHTML = '<p>Не удалось загрузить каталог. Обновите страницу для повтора.</p><button class="btn btn-ghost" onclick="location.reload()">Повторить</button>';
      mount.insertAdjacentElement('afterend', banner);
    }
    const burger = mount.querySelector('#burgerBtn');
    const navEl = mount.querySelector('.main-nav');
    if (burger && navEl) {
      const closeNav = () => {
        navEl.classList.remove('open');
        burger.setAttribute('aria-expanded', 'false');
      };
      burger.addEventListener('click', (event) => {
        event.stopPropagation();
        const willOpen = !navEl.classList.contains('open');
        UI.closeMenu();
        navEl.classList.toggle('open', willOpen);
        burger.setAttribute('aria-expanded', String(willOpen));
      });
      navEl.addEventListener('click', (event) => {
        if (event.target.closest('a')) closeNav();
      });
      document.addEventListener('click', (event) => {
        if (!event.target.closest('.site-header')) closeNav();
      });
      document.addEventListener('keydown', (event) => {
        if (event.key === 'Escape') closeNav();
      });
    }
    UI.bindLogos(mount);
    UI.initTheme();
  };

  const FOOTERS = {
    practice: [
      { title: 'Практика', links: [
        ['catalog.html', 'Каталог задач'],
        ['collections.html', 'Подборки по доменам'],
        ['courses.html', 'Курсы'],
        ['results.html', 'Мои результаты']
      ]},
      { title: 'Домены', links: [
        ['collections.html#integrations', 'Интеграции'],
        ['collections.html#system-design', 'Системный дизайн'],
        ['collections.html#databases', 'Базы данных и SQL'],
        ['collections.html#requirements', 'Требования']
      ]},
      { title: 'Платформа', links: [
        ['index.html', 'Главная'],
        ['index.html#pricing', 'Цены'],
        ['index.html#faq', 'Вопросы и ответы'],
        ['privacy.html', 'Обработка данных'],
        ['terms.html', 'Оферта']
      ]}
    ],
    course: [
      { title: 'Курсы', links: [
        ['courses.html', 'Курсы']
      ]},
      { title: 'Тренажёр', links: [
        ['index.html', 'Онлайн-тренажёр'],
        ['catalog.html', 'Каталог задач']
      ]},
      { title: 'Платформа', links: [
        ['index.html', 'Главная'],
        ['privacy.html', 'Обработка данных'],
        ['terms.html', 'Оферта']
      ]}
    ]
  };

  /* Ссылки для персонала (админка): по умолчанию скрыты (fail-closed),
     показываем только METHODIST/REVIEWER/LLM_ADMIN/SUPERADMIN после ready.
     Методист без ссылки всё равно пройдёт по прямому URL — скрытие лишь
     от лишних глаз, доступ решает бэк (403). */
  function paintStaffLinks(mount) {
    const scope = mount || document;
    const user = window.Api ? Api.user : null;
    const staff = user && ['METHODIST', 'REVIEWER', 'LLM_ADMIN', 'SUPERADMIN'].indexOf(user.role) >= 0;
    if (!staff) return;
    scope.querySelectorAll('[data-staff-only]').forEach((node) => {
      node.classList.remove('hidden');
    });
    const cols = scope.querySelectorAll('.footer-col');
    if (cols.length && !scope.querySelector('[data-admin-link]')) {
      const target = cols[cols.length - 2] || cols[cols.length - 1];
      if (target) {
        const link = document.createElement('a');
        link.href = 'admin.html';
        link.textContent = 'Админка';
        link.setAttribute('data-admin-link', '');
        target.appendChild(link);
      }
    }
  }

  UI.mountFooter = function (product) {
    const mount = document.getElementById('siteFooter');
    if (!mount) return;
    const isCourse = product === 'course';    const columns = FOOTERS[isCourse ? 'course' : 'practice'];
    const demo = !window.Api || Api.mode === 'embedded';
    const about = isCourse
      ? 'Уроки для аналитиков: теория, проверки понимания и практика.'
      : 'Тренажёр для системных и бизнес-аналитиков: практические задачи, предварительное автоматическое ревью и диагностика знаний.';
    mount.className = 'site-footer';
    mount.innerHTML = `
      <div class="wrap">
        <div class="footer-grid">
          <div class="footer-col">
            <a class="brand" href="index.html" title="AnalystGym — на главную" style="margin-bottom:14px">
              ${UI.logoImg()}
              <span>AnalystGym</span>
            </a>
            <p class="footer-note">${about}</p>
            ${demo ? '<p class="footer-note mono" style="margin-top:14px;font-size:12px">Статическое демо · решения и результаты в браузере · заявки отправляются отдельно</p>' : ''}
          </div>
          ${columns.map((col) => `
            <div class="footer-col">
              <h4>${UI.esc(col.title)}</h4>
              ${col.links.map(([href, label]) => href
                ? `<a href="${href}">${UI.esc(label)}</a>`
                : `<span class="nav-coming-soon">${UI.esc(label)}</span>`).join('')}
            </div>`).join('')}
          ${demo ? `<div class="footer-col">
            <h4>Демо</h4>
            <a href="#" data-action="reset-demo">Сбросить демо-данные</a>
          </div>` : ''}
        </div>
        <div class="footer-bottom">
          <span>© 2026 AnalystGym${demo ? ' · макет UX' : ''}</span>
          ${demo ? `<span id="storageMode">хранилище: ${window.Store.backend}</span>` : ''}
        </div>
      </div>`;

    UI.bindLogos(mount);
    paintStaffLinks(mount);
    if (window.Api && Api.ready && typeof Api.ready.then === 'function') {
      Api.ready.then(() => paintStaffLinks(mount)).catch(() => paintStaffLinks(mount));
    }
    mount.querySelectorAll('[data-action="reset-demo"]').forEach((link) => {
      link.addEventListener('click', (event) => {
        event.preventDefault();
        UI.confirm({
          title: 'Сбросить демо-данные?',
          text: 'Черновики решений, история ревью, результаты диагностики и прогресс курсов будут удалены из этого браузера.',
          confirmText: 'Сбросить',
          danger: true
        }).then((ok) => {
          if (!ok) return;
          window.Store.reset();
          UI.toast('Демо-данные сброшены', 'ok');
          setTimeout(() => window.location.reload(), 600);
        });
      });
    });
  };

  /* ---------- тосты ---------- */

  UI.toast = function (message, type, title) {
    let host = document.querySelector('.toasts');
    if (!host) {
      host = document.createElement('div');
      host.className = 'toasts';
      document.body.append(host);
    }
    const item = document.createElement('div');
    item.className = 'toast' + (type ? ' ' + type : '');
    item.innerHTML = (title ? `<b>${UI.esc(title)}</b>` : '') + UI.esc(message);
    host.append(item);
    setTimeout(() => {
      item.style.transition = 'opacity .25s, transform .25s';
      item.style.opacity = '0';
      item.style.transform = 'translateX(12px)';
      setTimeout(() => item.remove(), 260);
    }, 3600);
  };

  /* ---------- модалки ---------- */

  UI.closeModal = function () {
    document.querySelectorAll('.modal-backdrop').forEach((node) => node.remove());
    document.body.style.overflow = '';
  };

  /**
   * options: { title, text, html, confirmText, cancelText, danger, checklist: [] }
   * resolve(true|false)
   */
  UI.confirm = function (options) {
    const opts = options || {};
    return new Promise((resolve) => {
      const backdrop = document.createElement('div');
      backdrop.className = 'modal-backdrop';
      backdrop.innerHTML = `
        <div class="modal" role="dialog" aria-modal="true" aria-label="${UI.esc(opts.title || 'Подтверждение')}">
          <h3>${UI.esc(opts.title || 'Подтвердить?')}</h3>
          ${opts.text ? `<p>${UI.esc(opts.text)}</p>` : ''}
          ${opts.html || ''}
          ${opts.checklist && opts.checklist.length ? `<ul class="checklist">${opts.checklist.map((i) => `<li>${UI.esc(i)}</li>`).join('')}</ul>` : ''}
          <div class="modal-actions">
            <button type="button" class="btn btn-ghost" data-role="cancel">${UI.esc(opts.cancelText || 'Отмена')}</button>
            <button type="button" class="btn ${opts.danger ? 'btn-danger' : 'btn-primary'}" data-role="confirm">${UI.esc(opts.confirmText || 'Подтвердить')}</button>
          </div>
        </div>`;
      document.body.append(backdrop);
      document.body.style.overflow = 'hidden';

      let finished = false;
      const finish = (value) => {
        if (finished) return;
        finished = true;
        document.removeEventListener('keydown', onKey);
        UI.closeModal();
        resolve(value);
      };
      const dismiss = () => finish(opts.dismissValue === undefined ? false : opts.dismissValue);
      function onKey(event) {
        if (event.key === 'Escape') dismiss();
      }
      backdrop.querySelector('[data-role="confirm"]').addEventListener('click', () => finish(true));
      backdrop.querySelector('[data-role="cancel"]').addEventListener('click', () => finish(false));
      backdrop.addEventListener('click', (event) => { if (event.target === backdrop) dismiss(); });
      document.addEventListener('keydown', onKey);
      setTimeout(() => backdrop.querySelector('[data-role="confirm"]').focus(), 40);
    });
  };

  UI.modal = function (options) {
    const opts = options || {};
    const backdrop = document.createElement('div');
    backdrop.className = 'modal-backdrop';
    backdrop.innerHTML = `
      <div class="modal ${opts.wide ? 'wide' : ''}" role="dialog" aria-modal="true" aria-label="${UI.esc(opts.title || 'Диалог')}">
        ${opts.title ? `<h3>${UI.esc(opts.title)}</h3>` : ''}
        <div data-role="body">${opts.html || ''}</div>
        <div class="modal-actions">
          <button type="button" class="btn btn-ghost" data-role="close">${UI.esc(opts.closeText || 'Закрыть')}</button>
        </div>
      </div>`;
    const previousFocus = document.activeElement;
    document.body.append(backdrop);
    document.body.style.overflow = 'hidden';
    let closing = false;
    const close = async () => {
      if (closing || !backdrop.isConnected) return;
      closing = true;
      if (opts.beforeClose && !await opts.beforeClose()) { closing = false; return; }
      backdrop.remove();
      document.removeEventListener('keydown', onKey);
      document.body.style.overflow = document.querySelector('.modal-backdrop') ? 'hidden' : '';
      if (previousFocus?.isConnected) previousFocus.focus();
      opts.onClose?.();
    };
    function onKey(event) {
      if ([...document.querySelectorAll('.modal-backdrop')].at(-1) !== backdrop) return;
      if (event.key === 'Escape') { event.preventDefault(); close(); }
      if (event.key === 'Tab') {
        const focusable = [...backdrop.querySelectorAll('button,input,textarea,select,a[href],iframe,[tabindex="0"]')].filter(node => !node.disabled && node.getClientRects().length);
        const first = focusable[0], last = focusable.at(-1);
        if (event.shiftKey && document.activeElement === first) { event.preventDefault(); last?.focus(); }
        else if (!event.shiftKey && document.activeElement === last) { event.preventDefault(); first?.focus(); }
      }
    }
    document.addEventListener('keydown', onKey);
    backdrop.querySelector('[data-role="close"]').addEventListener('click', close);
    backdrop.addEventListener('click', (event) => { if (event.target === backdrop) close(); });
    queueMicrotask(() => { if (document.activeElement === previousFocus) backdrop.querySelector('input,textarea,select,button')?.focus(); });
    return { root: backdrop, body: backdrop.querySelector('[data-role="body"]'), close };
  };

  /* ---------- выпадающее меню ---------- */

  UI.menu = function (anchor, items) {
    UI.closeMenu();
    const rect = anchor.getBoundingClientRect();
    const menu = document.createElement('div');
    menu.className = 'menu';
    menu.style.top = `${rect.bottom + window.scrollY + 6}px`;
    menu.style.left = `${Math.max(12, rect.left + window.scrollX - 120)}px`;
    menu.innerHTML = items.map((item) => {
      if (item.separator) return '<div class="menu-sep"></div>';
      return `<button type="button" data-id="${UI.esc(item.id)}">${UI.esc(item.label)}${item.hint ? `<span class="k">${UI.esc(item.hint)}</span>` : ''}</button>`;
    }).join('');
    document.body.append(menu);

    menu.addEventListener('click', (event) => {
      const button = event.target.closest('button[data-id]');
      if (!button) return;
      const item = items.find((i) => i.id === button.dataset.id);
      UI.closeMenu();
      if (item && item.onSelect) item.onSelect(item);
    });

    setTimeout(() => {
      document.addEventListener('click', UI.closeMenu, { once: true });
    }, 0);
    return menu;
  };

  UI.closeMenu = function () {
    document.querySelectorAll('.menu').forEach((node) => node.remove());
  };

  /* ---------- диаграммы: Mermaid + PlantUML ---------- */

  /* Библиотеки весят 12 МБ, поэтому загружаются при первом рендере схемы, а не со страницей.
     v — начало sha256 файла: сервер кеширует vendor на год, и новое содержимое обязано
     получить новый адрес (проверяет tests/vendor-assets.test.cjs). */
  const DIAGRAM_LIBS = {
    mermaid: ['mermaid.min.js?v=18327bef70d9'],
    // PlantUML раскладывает часть схем через Graphviz (Viz.js), поэтому он идёт первым.
    plantuml: ['viz-global.js?v=ef2cd8a08b5c', 'plantuml.js?v=ab0a7b4962f2']
  };
  const libLoads = {};
  const latestRender = new WeakMap();
  let mermaidReady = false;
  let diagramSeq = 0;

  function loadScript(file) {
    return new Promise((resolve, reject) => {
      const script = document.createElement('script');
      script.src = './assets/vendor/' + file;
      script.async = false; // качаются параллельно, выполняются по порядку
      script.onload = resolve;
      script.onerror = () => {
        script.remove();
        reject(new Error('Не удалось загрузить построитель схем. Проверьте соединение и обновите предпросмотр.'));
      };
      document.head.appendChild(script);
    });
  }

  function loadDiagramLib(type) {
    if (!libLoads[type]) {
      libLoads[type] = Promise.all(DIAGRAM_LIBS[type].map(loadScript)).catch((error) => {
        delete libLoads[type]; // после сбоя сети следующая попытка начинает загрузку заново
        throw error;
      });
    }
    return libLoads[type];
  }

  async function mermaid() {
    if (!window.mermaid) await loadDiagramLib('mermaid');
    const lib = window.mermaid;
    if (!lib) throw new Error('Библиотека Mermaid не загружена');
    if (!mermaidReady) {
      lib.initialize({
        startOnLoad: false,
        securityLevel: 'strict',
        theme: 'neutral',
        flowchart: { useMaxWidth: true, htmlLabels: true },
        sequence: { useMaxWidth: true },
        themeVariables: { fontFamily: 'Inter, system-ui, sans-serif' }
      });
      mermaidReady = true;
    }
    return lib;
  }

  async function plantuml(source) {
    if (!window.PlantUMLCore) await loadDiagramLib('plantuml');
    const lib = window.PlantUMLCore;
    if (!lib) throw new Error('Библиотека PlantUML не загружена');
    return new Promise((resolve, reject) => {
      lib.renderToString(String(source).split(/\r?\n/), resolve, reject);
    });
  }

  /**
   * Рендер одного блока.
   * container — элемент, куда кладём svg; type — 'mermaid' | 'plantuml'; source — текст.
   */
  UI.renderDiagram = async function (container, type, source) {
    if (!container) return;
    const text = String(source || '').trim();
    // Пока библиотека грузится, текст успевают поменять: показываем только последний запрос.
    const request = {};
    latestRender.set(container, request);
    const current = () => latestRender.get(container) === request;
    if (!text) {
      container.innerHTML = '<div class="preview-empty">Пустая диаграмма.<br>Вставьте код слева — превью появится здесь.</div>';
      return;
    }
    if (!(type === 'plantuml' ? window.PlantUMLCore : window.mermaid)) {
      container.innerHTML = '<div class="preview-empty" role="status">Загружаем построитель схем…</div>';
    }
    try {
      let svg;
      if (type === 'plantuml') {
        svg = await plantuml(text);
      } else {
        const lib = await mermaid();
        diagramSeq += 1;
        svg = (await lib.render(`dg-${diagramSeq}-${Date.now().toString(36)}`, text)).svg;
      }
      if (!current()) return;
      container.innerHTML = svg;
      container.dataset.error = '';
    } catch (error) {
      if (!current()) return;
      const message = (error && (error.message || String(error))) || 'Ошибка синтаксиса';
      container.dataset.error = message;
      container.innerHTML = `<div class="preview-error">Не удалось построить диаграмму\n\n${UI.esc(message.slice(0, 600))}</div>`;
    }
  };

  /**
   * Рендер всех <div class="diagram-embed" data-type data-source> внутри root.
   * Источник хранится в data-source (encodeURIComponent), чтобы не экранировать HTML.
   */
  UI.renderEmbeddedDiagrams = async function (root) {
    const scope = root || document;
    const nodes = Array.from(scope.querySelectorAll('.diagram-embed[data-type]'));
    for (const node of nodes) {
      if (node.dataset.rendered === 'true') continue;
      node.dataset.rendered = 'true';
      const source = node.dataset.source ? decodeURIComponent(node.dataset.source) : node.textContent;
      node.textContent = '';
      await UI.renderDiagram(node, node.dataset.type, source);
    }
  };

  UI.embedDiagram = function (type, source, title) {
    return `<div class="diagram-embed" data-type="${UI.esc(type)}" data-source="${encodeURIComponent(source || '')}">
      ${title ? `<div class="preview-empty">${UI.esc(title)}</div>` : ''}
    </div>`;
  };

  /* ---------- простые сниппеты для редакторов диаграмм ---------- */

  UI.diagramSnippets = {
    mermaid: [
      { id: 'flow', label: 'flowchart', code: 'flowchart TD\n  A[Начало] --> B{Условие}\n  B -->|да| C[Действие]\n  B -->|нет| D[Альтернатива]\n' },
      { id: 'seq', label: 'sequence', code: 'sequenceDiagram\n  autonumber\n  actor Пользователь as U\n  participant Сервис as S\n  U->>S: запрос\n  S-->>U: ответ\n' },
      { id: 'er', label: 'ER', code: 'erDiagram\n  ENTITY_A ||--o{ ENTITY_B : "связь"\n  ENTITY_A {\n    bigint id PK\n    string name\n  }\n' },
      { id: 'state', label: 'state', code: 'stateDiagram-v2\n  [*] --> DRAFT\n  DRAFT --> ACTIVE: событие\n  ACTIVE --> [*]\n' }
    ],
    plantuml: [
      { id: 'seq', label: 'sequence', code: '@startuml\nautonumber\nactor Пользователь as U\nparticipant "Сервис" as S\ndatabase "БД" as DB\nU -> S: запрос\nS -> DB: чтение\nDB --> S: данные\nS --> U: ответ\n@enduml\n' },
      { id: 'activity', label: 'activity', code: '@startuml\nstart\n:Получить заявку;\nif (Данные полные?) then (да)\n  :Обработать;\nelse (нет)\n  :Запросить уточнение;\nendif\nstop\n@enduml\n' },
      { id: 'component', label: 'component', code: '@startuml\ncomponent "API Gateway" as GW\ncomponent "Сервис A" as A\ndatabase "БД" as DB\nGW --> A\nA --> DB\n@enduml\n' },
      { id: 'class', label: 'class', code: '@startuml\nclass Order {\n  +id\n  +status\n  +create()\n}\nclass OrderItem\nOrder "1" *-- "many" OrderItem\n@enduml\n' }
    ]
  };

  /** Форматированный текст из API/черновика: без событий, скриптов и сторонних встраиваний. */
  UI.safeHtml = function (value) {
    const template = document.createElement('template');
    template.innerHTML = String(value || '');
    const allowed = new Set('P BR STRONG B EM I U S UL OL LI BLOCKQUOTE PRE CODE H1 H2 H3 H4 H5 H6 TABLE THEAD TBODY TR TD TH HR DIV SPAN A'.split(' '));
    const paint = node => {
      if (node.nodeType === Node.TEXT_NODE) return UI.esc(node.textContent);
      if (node.nodeType !== Node.ELEMENT_NODE || ['SCRIPT', 'STYLE', 'IFRAME', 'OBJECT', 'SVG', 'MATH', 'TEMPLATE'].includes(node.tagName)) return '';
      if (node.classList.contains('diagram-embed') && ['plantuml', 'mermaid'].includes(node.dataset.type)) {
        try { return UI.embedDiagram(node.dataset.type, decodeURIComponent(node.dataset.source || '')); }
        catch (error) { return ''; }
      }
      const children = Array.from(node.childNodes).map(paint).join('');
      if (!allowed.has(node.tagName)) return children;
      const tag = node.tagName.toLowerCase();
      let attr = '';
      if (tag === 'a' && node.hasAttribute('href')) {
        try {
          const url = new URL(node.getAttribute('href'), location.href);
          if (['http:', 'https:', 'mailto:'].includes(url.protocol)) attr = ` href="${UI.esc(url.href)}" rel="noopener noreferrer"`;
        } catch (error) { /* Некорректную ссылку оставляем текстом. */ }
      }
      return `<${tag}${attr}>${children}</${tag}>`;
    };
    return Array.from(template.content.childNodes).map(paint).join('');
  };

  window.AppUI = UI;
})();
