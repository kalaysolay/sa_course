/* ============================================================
   task.js — рабочее место задачи
   Слева: условие. Справа: вкладки решения (документ / PlantUML / Mermaid).
   Внизу: процесс ревью → ответ двух агентов → история попыток.
   ============================================================ */

(function () {

  const TAB_TYPES = {
    doc: { label: 'Документ', kind: 'Текст', icon: '¶' },
    plantuml: { label: 'Схема', kind: 'Схема', icon: '◩' },
    mermaid: { label: 'Схема', kind: 'Схема', icon: '◭' }
  };

  /* Пользователь выбирает смысл схемы, а не язык разметки. Для каждого вида
     держим короткий рабочий пример в обоих поддерживаемых форматах.
     Это заготовки для редактирования, а не ответы на текущую задачу:
     нейтральные подписи не должны подсказывать критерии её решения.
     PlantUML — основной формат по продуктовому решению; Mermaid остаётся
     дополнительным. В хранилище и API по-прежнему передаём настоящий type,
     чтобы старые черновики, рендер и серверное ревью оставались совместимыми. */
  const DIAGRAM_TEMPLATES = [
    { id: 'sequence', label: 'Последовательность',
      plantuml: '@startuml\nactor "Пользователь" as U\nparticipant "Система" as S\nU -> S: Запрос\nS --> U: Ответ\n@enduml\n',
      mermaid: 'sequenceDiagram\n  actor U as Пользователь\n  participant S as Система\n  U->>S: Запрос\n  S-->>U: Ответ\n' },
    { id: 'process', label: 'Процесс',
      plantuml: '@startuml\nstart\n:Первый шаг;\nif (Условие?) then (Да)\n  :Следующий шаг;\nelse (Нет)\n  :Другой шаг;\nendif\nstop\n@enduml\n',
      mermaid: 'flowchart TD\n  A[Первый шаг] --> B{Условие?}\n  B -->|Да| C[Следующий шаг]\n  B -->|Нет| D[Другой шаг]\n' },
    { id: 'states', label: 'Состояния',
      plantuml: '@startuml\nstate "Новое" as New\nstate "В работе" as Active\nstate "Завершено" as Done\n[*] --> New\nNew --> Active: Начать\nActive --> Done: Завершить\nDone --> [*]\n@enduml\n',
      mermaid: 'stateDiagram-v2\n  state "Новое" as New\n  state "В работе" as Active\n  state "Завершено" as Done\n  [*] --> New\n  New --> Active: Начать\n  Active --> Done: Завершить\n  Done --> [*]\n' }
  ];

  let task = null;
  let solution = null;          // { tabs, activeTabId, updatedAt }
  let activeAttempt = null;     // попытка, которую сейчас показываем
  let saveTimer = null;
  let startedAt = Date.now();
  let timerId = null;
  let reviewRunning = false;
  let submitting = false;
  let serverPollTimer = null;
  let pollGeneration = 0;
  let reviewLimits = null;

  const el = {};

  const contentHtml = value => AppUI.safeHtml(value);

  /* ==================== инициализация ==================== */

  document.addEventListener('DOMContentLoaded', async () => {
    if (window.Api) await Api.ready;
    AppUI.mountHeader('catalog');
    AppUI.mountFooter();

    ['crumbs', 'taskHost', 'reviewProgressSection', 'reviewResultSection', 'attemptsSection', 'relatedSection']
      .forEach((id) => { el[id] = document.getElementById(id); });

    document.getElementById('speedUpBtn').classList.toggle('hidden', !!window.Api && Api.mode !== 'embedded');
    const id = AppUI.qs('id');
    let loadError = null;
    try {
      task = id ? (Api.mode === 'server' ? await Api.getTask(id) : Store.task(id)) : null;
    } catch (error) { loadError = error; }

    if (!task) {
      el.taskHost.innerHTML = `
        <div class="empty-state">
          <h3>${loadError && loadError.status !== 404 ? 'Не удалось загрузить задачу' : 'Задача не найдена'}</h3>
          <p class="muted" style="margin-bottom:16px">${loadError && loadError.status !== 404 ? 'Повторите загрузку страницы. Сохранённый черновик остаётся в этом браузере.' : 'Возможно, задача снята с публикации. Выберите задачу из каталога.'}</p>
          <button class="btn btn-ghost" onclick="location.reload()">Обновить</button>
          <a class="btn btn-primary" href="catalog.html">В каталог</a>
        </div>`;
      return;
    }

    document.title = `${task.title} — AnalystGym`;
    solution = loadSolution();
    // Версии согласуем до отрисовки, конфликт явно разрешает пользователь.
    await pullServerDraft();
    activeAttempt = Store.lastAttempt(task.id);

    renderCrumbs();
    renderWorkspace();
    renderRelated();
    bindTabBar();
    mountActiveTab();
    startTimer();

    if (Api.serverPractice()) {
      try { reviewLimits = await Api.getReviewLimits(); } catch (error) { /* Сервер проверит лимит при submit. */ }
      paintSubmitNote();
      await restoreServerSubmission();
    }
    const demo = Api.mode === 'embedded' || reviewLimits?.engine === 'mock';
    if (demo) el.taskHost.insertAdjacentHTML('afterbegin', '<p class="info-box">Проверка ИИ в этом режиме недоступна. Можно написать решение и сравнить его с эталоном.</p>');

    let last = Store.lastAttempt(task.id);
    // Человек нажал «Отправить» до входа: выполняем это один раз. Намерение снимаем заранее, чтобы обновление не повторило отправку.
    const submitNow = Api.serverPractice() && Store.submitIntent() === task.id && last?.status !== 'in_review';
    Store.clearSubmitIntent();
    if (submitNow) {
      renderAttempts();
      askSubmit();
      return;
    }
    const selectedId = AppUI.qs('attempt');
    if (selectedId && Api.serverPractice()) {
      try {
        const selected = await Api.getAttempt(selectedId);
        if (selected.taskId !== task.id) throw new Error('Попытка другой задачи');
        last = { id: selectedId, taskId: task.id, status: selected.status, review: selected.review, submittedAt: selected.submittedAt, server: true, tabs: [] };
      } catch (error) { AppUI.toast('Не удалось открыть указанную попытку.', 'warn'); }
    }
    if (last && last.status === 'in_review') {
      /* ревью не завершилось (обновление страницы) — перезапускаем на сохранённом снимке */
      if (last.server) {
        if (window.Api && Api.serverPractice()) startServerPoll(last, { resume: true });
      } else if (!window.Api || Api.mode === 'embedded') startReview(last, { resume: true });
    } else if (last && last.status === 'reviewed') {
      showReview(last);
    }

    renderAttempts();
  });

  // Перед сменой аккаунта сохраняем редактор ещё в его прежнее пространство и гасим таймеры.
  window.addEventListener('ag:before-account-change', () => {
    clearTimeout(saveTimer);
    clearTimeout(serverDraftTimer);
    clearInterval(serverPollTimer);
    pollGeneration++;
    if (task && solution) Store.saveSolution(task.id, solution);
    solution = null;
    task = null;
  });

  window.addEventListener('ag:session-expired', () => {
    clearTimeout(serverDraftTimer);
    if (task && solution) Store.saveSolution(task.id, solution);
  });

  function loadSolution() {
    const saved = Store.solution(task.id);
    if (saved && saved.tabs && saved.tabs.length) return saved;
    const tabs = (task.starterTabs || []).map((tab, index) => ({
      id: 'tab_' + index + '_' + Math.random().toString(36).slice(2, 6),
      type: tab.type,
      title: tab.title,
      content: tab.content || ''
    }));
    if (!tabs.length) {
      tabs.push({ id: 'tab_doc_1', type: 'doc', title: 'Решение', content: '' });
    }
    return { tabs, activeTabId: tabs[0].id, updatedAt: null };
  }

  function persist() {
    if (!task || !solution) return;
    solution = Store.saveSolution(task.id, solution);
    paintSaved();
    scheduleServerDraft();
  }

  /* Черновик на сервер — best-effort копией: локальный Store первичен,
     сервер нужен для другого устройства. Ошибки глотаем молча, иначе
     каждое движение курсора без сети давало бы тосты. */
  let serverDraftTimer = null;
  let serverDraftLoaded = false;
  let serverDraftVersion = null;
  let serverDraftChain = Promise.resolve();
  function scheduleServerDraft() {
    if (!task || !solution || !window.Api || !Api.serverPractice() || !serverDraftLoaded) return;
    clearTimeout(serverDraftTimer);
    serverDraftTimer = setTimeout(() => {
      if (!task || !solution) return;
      const id = task.id;
      const owner = Store.owner();
      const tabs = JSON.parse(JSON.stringify(solution.tabs));
      serverDraftChain = serverDraftChain.then(async () => {
        if (!task || !solution || Store.owner() !== owner || !serverDraftLoaded) return;
        try {
          const saved = await Api.saveDraft(id, tabs, serverDraftVersion);
          if (!task || !solution || Store.owner() !== owner) return;
          serverDraftVersion = saved.version;
          solution.serverVersion = saved.version;
          solution.serverUpdatedAt = saved.updatedAt;
          Store.saveSolution(id, solution, false);
        } catch (error) {
          if (error.status === 409) {
            serverDraftLoaded = false;
            AppUI.toast('Черновик изменён в другой вкладке. Локальная копия сохранена; обновите страницу для выбора версии.', 'warn');
          } else {
            AppUI.toast('Черновик сохранён в браузере. Синхронизация с сервером пока не удалась.', 'warn');
          }
        }
      });
    }, 1500);
  }

  /* Конфликт не решаем временем часов разных устройств: сравниваем серверные версии и спрашиваем. */
  async function pullServerDraft() {
    try {
      if (!window.Api) return;
      await Api.ready;
      if (!Api.serverPractice()) return;
      const draft = await Api.getDraft(task.id);
      if (!draft || !task || !solution) return;
      serverDraftVersion = draft.version ?? null;
      serverDraftLoaded = true;
      const tabs = draft && Array.isArray(draft.tabs) ? draft.tabs.filter((t) => t && t.type) : [];
      if (!tabs.length) return;
      const local = Store.solution(task.id);
      if (local && JSON.stringify(local.tabs) !== JSON.stringify(tabs)) {
        if (local.serverVersion === draft.version) return;
        const keepLocal = await AppUI.confirm({
          title: 'Есть две версии решения',
          text: 'На этом устройстве: ' + (local.updatedAt ? new Date(local.updatedAt).toLocaleString('ru-RU') : 'дата неизвестна')
            + '. В аккаунте: ' + (draft.updatedAt ? new Date(draft.updatedAt).toLocaleString('ru-RU') : 'дата неизвестна')
            + '. Выбранная версия заменит другую.',
          confirmText: 'Оставить с этого устройства', cancelText: 'Взять из аккаунта', dismissValue: null
        });
        // Отправлять после входа собирались решение с этого устройства, а не прежнюю версию из аккаунта.
        if (!keepLocal) Store.clearSubmitIntent();
        if (keepLocal === null) {
          serverDraftLoaded = false;
          return; // Закрытие диалога не является согласием заменить локальную работу.
        }
        if (keepLocal) {
          solution.serverVersion = draft.version;
          return;
        }
      }
      const activeOk = tabs.some((t) => t.id && (!solution.activeTabId || t.id === solution.activeTabId));
      solution = { tabs, activeTabId: activeOk && solution.activeTabId ? solution.activeTabId : tabs[0].id,
        updatedAt: draft.updatedAt ? Date.parse(draft.updatedAt) : null,
        serverVersion: draft.version, serverUpdatedAt: draft.updatedAt };
      Store.saveSolution(task.id, solution, false);
    } catch (error) {
      /* сервера нет или черновика нет — остаёмся на стартовых вкладках */
    }
  }

  function schedulePersist() {
    const dot = document.getElementById('saveDot');
    if (dot) dot.classList.add('busy');
    clearTimeout(saveTimer);
    saveTimer = setTimeout(persist, 450);
  }

  function paintSaved() {
    const dot = document.getElementById('saveDot');
    const label = document.getElementById('saveLabel');
    if (dot) dot.classList.remove('busy');
    if (label) {
      const saved = Store.solution(task.id);
      label.textContent = saved && saved.updatedAt
        ? `черновик сохранён ${new Date(saved.updatedAt).toLocaleTimeString('ru-RU', { hour: '2-digit', minute: '2-digit' })}`
        : 'черновик не сохранён';
    }
    const words = document.getElementById('wordCount');
    if (words) {
      const text = solution.tabs
        .filter((t) => t.type === 'doc')
        .map((t) => String(t.content || '').replace(/<[^>]*>/g, ' '))
        .join(' ');
      const count = text.trim() ? text.trim().split(/\s+/).length : 0;
      words.textContent = `${count} ${AppUI.plural(count, ['слово', 'слова', 'слов'])} · ${solution.tabs.length} ${AppUI.plural(solution.tabs.length, ['вкладка', 'вкладки', 'вкладок'])}`;
    }
  }

  function startTimer() {
    const node = document.getElementById('taskTimer');
    if (!node) return;
    timerId = setInterval(() => {
      const sec = Math.floor((Date.now() - startedAt) / 1000);
      const mm = String(Math.floor(sec / 60)).padStart(2, '0');
      const ss = String(sec % 60).padStart(2, '0');
      node.textContent = `${mm}:${ss}`;
    }, 1000);
  }

  /* ==================== крошки и навигация ==================== */

  function renderCrumbs() {
    const all = Store.tasks();
    const index = all.findIndex((t) => t.id === task.id);
    const prev = index > 0 ? all[index - 1] : null;
    const next = index >= 0 && index < all.length - 1 ? all[index + 1] : null;
    const collections = Store.collectionsOfTask(task.id);

    el.crumbs.innerHTML = `
      <a href="catalog.html">Каталог</a>
      ${collections.length ? `<span class="sep">/</span><a href="collections.html#${AppUI.esc(collections[0].id)}">${AppUI.esc(collections[0].name)}</a>` : ''}
      <span class="sep">/</span>
      <span style="color:var(--text-2)">${AppUI.esc(task.title.slice(0, 60))}${task.title.length > 60 ? '…' : ''}</span>
      <div class="grow"></div>
      ${prev ? `<a href="task.html?id=${AppUI.esc(prev.id)}" title="${AppUI.esc(prev.title)}">← предыдущая</a>` : ''}
      ${next ? `<a href="task.html?id=${AppUI.esc(next.id)}" title="${AppUI.esc(next.title)}">следующая →</a>` : ''}
    `;
  }

  /* ==================== рабочая область ==================== */

  function renderWorkspace() {
    const collections = Store.collectionsOfTask(task.id);
    el.taskHost.innerHTML = `
      <div class="workspace">
        <!-- ---------- УСЛОВИЕ ---------- -->
        <section class="pane" aria-label="Условие задачи">
          <div class="pane-head">
            <div>
              <h1 class="title">${AppUI.esc(task.title)}</h1>
              <div class="row mt-8" style="gap:8px;flex-wrap:wrap">
                ${AppUI.levelPill(task.level)}
                <span class="badge">${task.timeMin} мин</span>
                ${Api.mode === 'embedded' ? `<span class="badge">решили ${task.solvedRate}%</span><span class="badge badge-info">${task.attempts} ${AppUI.plural(task.attempts, ['попытка', 'попытки', 'попыток'])}</span>` : ''}
                ${collections.map((c) => `<span class="badge">${AppUI.esc(c.icon || '')} ${AppUI.esc(c.name)}</span>`).join('')}
              </div>
            </div>
          </div>
          <div class="pane-scroll">
            <div class="statement">
              <div class="info-box" style="margin-top:0">
                <div class="ib-title">Коротко</div>
                <p style="margin:0">${contentHtml(task.statement.brief)}</p>
              </div>
              ${renderStatement()}
              ${renderRubric()}
              ${renderHints()}
              ${renderAuthorSolution()}
              <div class="info-box mt-16" data-ai-disclaimer>
                <div class="ib-title">ИИ может ошибаться</div>
                <p style="margin:0">Разбор вашего решения создаёт искусственный интеллект, а не человек. ИИ может неверно понять контекст, пропустить важные детали или дать ошибочную оценку и рекомендации. Разбор предназначен для обучения и не заменяет проверку специалистом. Самостоятельно проверяйте выводы: решение об их применении и ответственность за него остаются за вами.</p>
              </div>
            </div>
          </div>
        </section>

        <!-- ---------- РЕШЕНИЕ ---------- -->
        <section class="pane" aria-label="Ваше решение">
          <div class="pane-head">
            <span class="panel-title">Ваше решение</span>
            <span class="badge" id="taskTimerWrap">на задаче <b id="taskTimer" style="margin-left:4px">00:00</b></span>
            <div class="actions">
              <button class="btn btn-ghost btn-sm" type="button" id="resetSolution" title="Вернуть стартовые вкладки">Сбросить</button>
              <button class="btn btn-primary btn-sm" type="button" id="submitBtn">Отправить решение</button>
            </div>
          </div>
          <p class="submit-note hidden" id="submitNote"></p>
          <div class="tabs-bar" id="tabsBar" role="tablist"></div>
          <div class="tab-panel" id="tabPanel"></div>
          <div class="solution-foot">
            <span class="save-dot" id="saveDot"></span>
            <span id="saveLabel">черновик</span>
            <span class="dim">·</span>
            <span id="wordCount"></span>
            <div class="grow"></div>
            <span class="dim">Ctrl+S — сохранить, Ctrl+Enter — отправить</span>
          </div>
        </section>
      </div>`;

    document.getElementById('submitBtn').addEventListener('click', askSubmit);
    paintSubmitNote();
    document.getElementById('resetSolution').addEventListener('click', resetSolution);
    document.addEventListener('keydown', onShortcut);
    paintSaved();
  }

  /** Привычное «сохранить» только сохраняет; отправка тратит бесплатный разбор, поэтому у неё своё сочетание. */
  function onShortcut(event) {
    if (!(event.ctrlKey || event.metaKey) || !task || !solution) return;
    // «ы» — та же клавиша в русской раскладке, иначе браузер предложит сохранить страницу.
    if (['s', 'ы'].includes(String(event.key).toLowerCase())) {
      event.preventDefault();
      if (event.repeat) return;
      clearTimeout(saveTimer);
      persist();
      if (Store.backend === 'memory') AppUI.toast('Браузер не даёт сохранить черновик. Скопируйте решение, прежде чем закрыть вкладку.', 'warn');
      else AppUI.toast('Черновик сохранён', 'ok');
    } else if (event.key === 'Enter' && !event.repeat && !document.querySelector('.modal-backdrop')) {
      event.preventDefault();
      askSubmit();
    }
  }

  const loginHref = (mode) => 'login.html?' + (mode ? 'mode=' + mode + '&' : '')
    + 'next=' + encodeURIComponent('task.html?id=' + encodeURIComponent(task.id));

  /** Всё, что нужно знать до отправки, видно под кнопкой отправки: отдельное окно для этого не нужно. */
  function paintSubmitNote() {
    const note = document.getElementById('submitNote');
    if (!note || Api.mode !== 'server') return;
    const quota = reviewLimits?.freeQuota;
    const left = quota ? Math.max(0, quota.total - quota.usedTaskIds.length) : 0;
    const access = !Api.user ? `Для разбора нужна <a href="${loginHref('register')}">бесплатная регистрация</a>, решение сохранится.`
      : !quota ? ''
      : quota.usedTaskIds.includes(task.id) ? 'Повторный разбор этой задачи бесплатный.'
      : left ? `Бесплатных разборов осталось: ${left} из ${quota.total}.`
      : 'Бесплатные разборы использованы. Повторные по тем же задачам доступны.';
    note.innerHTML = `${access} Решение читает ИИ: не вставляйте секреты и рабочие данные компании.`.trim();
    note.classList.remove('hidden');
  }

  function renderStatement() {
    const s = task.statement;
    const list = (items, ordered) => {
      const tag = ordered ? 'ol' : 'ul';
      return `<${tag}>${items.map((i) => `<li>${contentHtml(i)}</li>`).join('')}</${tag}>`;
    };
    return `
      <h2>Контекст</h2>
      ${s.context.map((p) => `<p>${contentHtml(p)}</p>`).join('')}
      <h2>Что нужно сделать</h2>
      <p><strong>${contentHtml(s.goal)}</strong></p>
      <h2>Входные данные</h2>
      ${list(s.inputs)}
      <h2>Что должно быть в решении</h2>
      ${list(s.deliverables, true)}
      <h2>Ограничения</h2>
      ${list(s.constraints)}
      <blockquote><strong>Как это звучит на собеседовании.</strong><br>${contentHtml(s.interview)}</blockquote>
    `;
  }

  function renderRubric() {
    const items = task.rubric || [];
    const weightLabel = { high: 'ключевой', mid: 'важный', low: 'плюс' };
    return `
      <details class="fold">
        <summary>Критерии оценки · ${items.length} ${AppUI.plural(items.length, ['пункт', 'пункта', 'пунктов'])}</summary>
        <div class="fold-body">
          <p class="muted" style="font-size:12.5px;margin-bottom:12px">
            Ревью оценивает не «верно/неверно», а качество решения: агенты идут по этому списку
            и ищут подтверждения в вашем тексте.
          </p>
          <ul class="rubric-list">
            ${items.map((c) => `<li><span class="w ${c.weight === 'high' ? 'high' : c.weight === 'mid' ? 'mid' : ''}">${c.weightValue ? AppUI.esc(String(c.weightValue)) + '/10' : weightLabel[c.weight] || ''}</span><span>${AppUI.esc(c.title)}</span></li>`).join('')}
          </ul>
        </div>
      </details>`;
  }

  function renderHints() {
    const hints = task.hints || [];
    if (!hints.length) return '';
    return `
      <details class="fold" id="hintsFold">
        <summary>Подсказки · ${hints.length}</summary>
        <div class="fold-body">
          <div id="hintsHost">
            <p class="muted" style="font-size:13px">Подсказки открываются по одной — так полезнее для тренировки.</p>
          </div>
          <button class="btn btn-ghost btn-sm mt-16" type="button" id="hintBtn">Показать подсказку</button>
        </div>
      </details>`;
  }

  function renderAuthorSolution() {
    const author = task.authorSolution || {};
    const hasContent = author.doc || author.plantuml || author.mermaid;
    if (!hasContent && Api.mode === 'embedded') return '';
    return `
      <details class="fold" id="authorFold">
        <summary>Эталонное решение автора</summary>
        <div class="fold-body" id="authorBody">
          <div class="info-box" style="margin-top:0">
            <div class="ib-title">Спойлер</div>
            <p style="margin:0;font-size:13px">Смотреть эталон имеет смысл после собственного решения и ревью — иначе тренировка теряет смысл.</p>
          </div>
        </div>
      </details>`;
  }

  async function mountAuthorSolution() {
    const body = document.getElementById('authorBody');
    if (!body || body.dataset.mounted === 'true' || body.dataset.loading === 'true') return;
    if (Api.mode !== 'embedded') {
      body.dataset.loading = 'true';
      const taskId = task.id;
      try {
        const author = await Api.getReference(taskId);
        if (!task || task.id !== taskId) return;
        task.authorSolution = author;
      } catch (error) {
        body.innerHTML = `<p>${error.status === 403 || error.status === 401
          ? 'Эталон откроется после ревью вашего решения.' : 'Не удалось загрузить эталон. Закройте и откройте блок для повтора.'}</p>`;
        return;
      } finally { delete body.dataset.loading; }
    }
    body.dataset.mounted = 'true';
    const author = task.authorSolution || {};
    const parts = [];
    if (author.doc) parts.push(contentHtml(author.doc));
    if (author.plantuml) parts.push(`<h3 style="font-size:14px;margin:18px 0 6px">Схема (PlantUML)</h3>${AppUI.embedDiagram('plantuml', author.plantuml)}`);
    if (author.mermaid) parts.push(`<h3 style="font-size:14px;margin:18px 0 6px">Схема (Mermaid)</h3>${AppUI.embedDiagram('mermaid', author.mermaid)}`);
    body.insertAdjacentHTML('beforeend', `<div class="statement" style="padding:0">${parts.join('')}</div>`);
    AppUI.renderEmbeddedDiagrams(body);
  }

  /* ==================== вкладки ==================== */

  function bindTabBar() {
    const bar = document.getElementById('tabsBar');
    if (!bar) return;

    bar.addEventListener('click', (event) => {
      const addBtn = event.target.closest('#addTabBtn');
      if (addBtn) {
        event.stopPropagation();
        AppUI.menu(addBtn, [
          { id: 'doc', label: 'Документ', onSelect: () => addTab('doc') },
          { id: 'diagram', label: 'Схема', onSelect: chooseDiagram }
        ]);
        return;
      }

      // Действия относятся к той вкладке, у которой открыто меню, даже если
      // сейчас редактируется другая. Не переключаем и не теряем её содержимое.
      const actions = event.target.closest('[data-tab-menu]');
      if (actions) {
        event.stopPropagation();
        const id = actions.dataset.tabMenu;
        AppUI.menu(actions, [
          { id: 'rename', label: 'Переименовать', onSelect: () => renameTab(id) },
          { id: 'duplicate', label: 'Создать копию', onSelect: () => duplicateTab(id) },
          ...(solution.tabs.length > 1 ? [{ id: 'remove', label: 'Удалить', onSelect: () => removeTab(id) }] : [])
        ]);
        return;
      }

      const tabBtn = event.target.closest('[data-tab-id]');
      if (tabBtn) {
        solution.activeTabId = tabBtn.dataset.tabId;
        persist();
        mountActiveTab();
      }
    });

    bar.addEventListener('dblclick', (event) => {
      const tab = event.target.closest('[data-tab-id]');
      if (tab) renameTab(tab.dataset.tabId);
    });
  }

  function paintTabs() {
    const bar = document.getElementById('tabsBar');
    if (!bar) return;
    bar.innerHTML = solution.tabs.map((tab) => {
      const type = TAB_TYPES[tab.type] || TAB_TYPES.doc;
      const selected = tab.id === solution.activeTabId;
      return `
        <div class="tab-group" role="presentation">
        <button type="button" class="tab" role="tab" data-tab-id="${AppUI.esc(tab.id)}" aria-selected="${selected}" title="Двойной клик — переименовать">
          <span class="kind">${type.kind}</span>
          <span>${AppUI.esc(tab.title)}</span>
        </button>
        <button type="button" class="tab-actions" data-tab-menu="${AppUI.esc(tab.id)}" aria-label="Действия вкладки ${AppUI.esc(tab.title)}" aria-haspopup="true">⋯</button>
        </div>`;
    }).join('') + `<button type="button" class="tab-add" id="addTabBtn">+ Добавить</button>`;
  }

  /* Окно создания ничего не меняет до явного нажатия «Добавить схему».
     Дополнительный формат выбирается только для новой схемы: переключение
     не пытается автоматически конвертировать написанный пользователем код. */
  function chooseDiagram() {
    const dialog = AppUI.modal({ title: 'Добавить схему', closeText: 'Отмена', html: `
      <p>Выберите, что хотите описать. Откроется пример, который можно изменить.</p>
      <form id="newDiagramForm">
        <div class="field"><label for="diagramKind">Вид схемы</label><select id="diagramKind">${DIAGRAM_TEMPLATES.map(t => `<option value="${t.id}">${t.label}</option>`).join('')}</select></div>
        <details class="fold mb-16"><summary>Дополнительные настройки</summary><div class="fold-body field">
          <label for="diagramFormat">Формат исходного текста</label>
          <select id="diagramFormat"><option value="plantuml">PlantUML — основной</option><option value="mermaid">Mermaid — дополнительный</option></select>
        </div></details>
        <button class="btn btn-primary" type="submit">Добавить схему</button>
      </form>` });
    dialog.body.querySelector('form').addEventListener('submit', event => {
      event.preventDefault();
      const template = DIAGRAM_TEMPLATES.find(t => t.id === dialog.body.querySelector('#diagramKind').value);
      const format = dialog.body.querySelector('#diagramFormat').value;
      if (!template || !['plantuml', 'mermaid'].includes(format)) return;
      // Смена аккаунта гасит открытый редактор. Запоздалое подтверждение
      // из его окна не должно создать вкладку уже в другом пространстве.
      if (!solution || !task) { dialog.close(); return; }
      dialog.close(); addTab(format, template);
    });
    dialog.body.querySelector('#diagramKind').focus();
  }

  /** Создание дополняет весь комплект решения; активность вкладки влияет только на редактор. */
  function addTab(type, template) {
    const count = solution.tabs.filter(t => (t.type === 'doc') === (type === 'doc')).length + 1;
    const title = type === 'doc' ? `Документ ${count}` : `${template.label} ${count}`;
    const stub = type === 'doc' ? '<p></p>' : template[type];
    const tab = { id: 'tab_' + Date.now().toString(36) + Math.random().toString(36).slice(2, 5), type, title, content: stub };
    solution.tabs.push(tab);
    solution.activeTabId = tab.id;
    persist();
    mountActiveTab();
  }

  function removeTab(id) {
    const tab = solution.tabs.find((t) => t.id === id);
    if (!tab) return;
    AppUI.confirm({
      title: 'Закрыть вкладку?',
      text: `«${tab.title}» будет удалена вместе с содержимым. Отменить это действие нельзя.`,
      confirmText: 'Закрыть вкладку',
      danger: true
    }).then((ok) => {
      if (!ok) return;
      solution.tabs = solution.tabs.filter((t) => t.id !== id);
      if (solution.activeTabId === id) solution.activeTabId = solution.tabs[0].id;
      persist();
      mountActiveTab();
      AppUI.toast('Вкладка закрыта');
    });
  }

  function renameTab(id = solution.activeTabId) {
    const tab = solution.tabs.find((t) => t.id === id);
    if (!tab) return;
    const dialog = AppUI.modal({
      title: 'Название вкладки',
      html: `<div class="field"><label for="tabTitleInput">Как подписать вкладку</label><input id="tabTitleInput" type="text" value="${AppUI.esc(tab.title)}" maxlength="60"></div>`,
      closeText: 'Готово'
    });
    const input = dialog.body.querySelector('#tabTitleInput');
    input.focus();
    input.select();
    const apply = () => {
      const value = input.value.trim();
      if (value) tab.title = value;
      persist();
      paintTabs();
      dialog.close();
    };
    input.addEventListener('keydown', (e) => { if (e.key === 'Enter') { e.preventDefault(); apply(); } });
    dialog.root.querySelector('[data-role="close"]').addEventListener('click', apply);
  }

  function duplicateTab(id = solution.activeTabId) {
    const tab = solution.tabs.find((t) => t.id === id);
    if (!tab) return;
    const copy = Object.assign({}, tab, { id: 'tab_' + crypto.randomUUID(), title: tab.title + ' (копия)' });
    solution.tabs.splice(solution.tabs.indexOf(tab) + 1, 0, copy);
    solution.activeTabId = copy.id;
    persist();
    mountActiveTab();
  }

  function resetSolution() {
    AppUI.confirm({
      title: 'Сбросить решение?',
      text: 'Все вкладки вернутся к стартовому состоянию задачи. Написанное будет удалено, но отправленные ранее ревью останутся в истории.',
      confirmText: 'Сбросить',
      danger: true
    }).then((ok) => {
      if (!ok) return;
      Store.clearSolution(task.id);
      solution = loadSolution();
      paintTabs();
      mountActiveTab();
      paintSaved();
      AppUI.toast('Решение сброшено к стартовому', 'warn');
    });
  }

  function activeTab() {
    return solution.tabs.find((t) => t.id === solution.activeTabId) || solution.tabs[0];
  }

  function mountActiveTab() {
    paintTabs();
    const panel = document.getElementById('tabPanel');
    if (!panel) return;
    const tab = activeTab();
    if (!tab) { panel.innerHTML = ''; return; }
    panel.innerHTML = '';
    if (tab.type === 'doc') mountDocEditor(panel, tab);
    else mountDiagramEditor(panel, tab);

    const fold = document.getElementById('authorFold');
    if (fold && !fold.dataset.bound) {
      fold.dataset.bound = 'true';
      fold.addEventListener('toggle', () => { if (fold.open) mountAuthorSolution(); });
    }
    const hintsFold = document.getElementById('hintsFold');
    if (hintsFold && !hintsFold.dataset.bound) {
      hintsFold.dataset.bound = 'true';
      let shown = 0;
      const host = document.getElementById('hintsHost');
      const button = document.getElementById('hintBtn');
      button.addEventListener('click', () => {
        if (shown >= (task.hints || []).length) return;
        const hint = task.hints[shown];
        shown += 1;
        const node = document.createElement('div');
        node.className = 'info-box';
        node.innerHTML = `<div class="ib-title">Подсказка ${shown}</div><p style="margin:0;font-size:13px">${AppUI.esc(hint)}</p>`;
        host.append(node);
        if (shown >= task.hints.length) {
          button.textContent = 'Все подсказки показаны';
          button.disabled = true;
        }
      });
    }
  }

  /* ---------- WYSIWYG ---------- */

  const DOC_TOOLS = [
    { cmd: 'formatBlock', value: 'h2', label: 'H2', title: 'Заголовок раздела' },
    { cmd: 'formatBlock', value: 'h3', label: 'H3', title: 'Подзаголовок' },
    { cmd: 'formatBlock', value: 'p', label: '¶', title: 'Обычный текст' },
    { sep: true },
    { cmd: 'bold', label: 'B', title: 'Жирный (Ctrl+B)', style: 'font-weight:700' },
    { cmd: 'italic', label: 'I', title: 'Курсив (Ctrl+I)', style: 'font-style:italic' },
    { cmd: 'underline', label: 'U', title: 'Подчёркнутый (Ctrl+U)', style: 'text-decoration:underline' },
    { cmd: 'strikeThrough', label: 'S', title: 'Зачёркнутый', style: 'text-decoration:line-through' },
    { sep: true },
    { cmd: 'insertUnorderedList', label: '•—', title: 'Маркированный список' },
    { cmd: 'insertOrderedList', label: '1.', title: 'Нумерованный список' },
    { cmd: 'formatBlock', value: 'blockquote', label: '❝', title: 'Цитата / вывод' },
    { sep: true },
    { action: 'code', label: '</>', title: 'Фрагмент кода' },
    { action: 'pre', label: 'PRE', title: 'Блок кода' },
    { action: 'link', label: '🔗', title: 'Ссылка' },
    { action: 'table', label: '▦', title: 'Таблица' },
    { action: 'hr', label: '—', title: 'Разделитель' },
    { sep: true },
    { cmd: 'removeFormat', label: '⌫', title: 'Очистить форматирование' },
    { cmd: 'undo', label: '↶', title: 'Отменить' },
    { cmd: 'redo', label: '↷', title: 'Повторить' }
  ];

  function mountDocEditor(panel, tab) {
    panel.innerHTML = `
      <div class="editor-toolbar" id="editorToolbar">
        ${DOC_TOOLS.map((tool) => tool.sep
          ? '<span class="sep"></span>'
          : `<button type="button" data-cmd="${AppUI.esc(tool.cmd || '')}" data-value="${AppUI.esc(tool.value || '')}" data-action="${AppUI.esc(tool.action || '')}" title="${AppUI.esc(tool.title || '')}" style="${AppUI.esc(tool.style || '')}">${AppUI.esc(tool.label)}</button>`).join('')}
      </div>
      <div class="wysiwyg" id="docEditor" contenteditable="true" spellcheck="true"
           data-placeholder="Опишите решение: контекст, ваше предложение, альтернативы, цифры. Структурируйте заголовками — ревью читает и её.">${contentHtml(tab.content)}</div>`;

    const editor = document.getElementById('docEditor');

    editor.addEventListener('input', () => {
      tab.content = editor.innerHTML;
      schedulePersist();
    });
    editor.addEventListener('blur', () => { tab.content = editor.innerHTML; persist(); });
    editor.addEventListener('paste', (event) => {
      event.preventDefault();
      const text = (event.clipboardData || window.clipboardData).getData('text/plain');
      document.execCommand('insertText', false, text);
    });

    document.getElementById('editorToolbar').addEventListener('mousedown', (event) => {
      const button = event.target.closest('button');
      if (!button) return;
      event.preventDefault();
      editor.focus();

      if (button.dataset.cmd) {
        if (button.dataset.cmd === 'formatBlock') {
          document.execCommand('formatBlock', false, `<${button.dataset.value}>`);
        } else {
          document.execCommand(button.dataset.cmd, false, null);
        }
      }

      switch (button.dataset.action) {
        case 'code': {
          const selection = window.getSelection().toString();
          document.execCommand('insertHTML', false, `<code>${AppUI.esc(selection || 'код')}</code>&nbsp;`);
          break;
        }
        case 'pre': {
          const selection = window.getSelection().toString();
          document.execCommand('insertHTML', false, `<pre><code>${AppUI.esc(selection || '// код')}</code></pre><p><br></p>`);
          break;
        }
        case 'link': {
          const url = window.prompt('Ссылка', 'https://');
          if (url) document.execCommand('createLink', false, url);
          break;
        }
        case 'table': {
          document.execCommand('insertHTML', false,
            '<table><thead><tr><th>Параметр</th><th>Значение</th><th>Комментарий</th></tr></thead><tbody><tr><td>&nbsp;</td><td>&nbsp;</td><td>&nbsp;</td></tr><tr><td>&nbsp;</td><td>&nbsp;</td><td>&nbsp;</td></tr></tbody></table><p><br></p>');
          break;
        }
        case 'hr':
          document.execCommand('insertHTML', false, '<hr><p><br></p>');
          break;
        default: break;
      }

      tab.content = editor.innerHTML;
      schedulePersist();
      paintToolbarState(editor);
    });

    if (!document.documentElement.dataset.selectionBound) {
      document.documentElement.dataset.selectionBound = 'true';
      document.addEventListener('selectionchange', () => {
        const editor = document.getElementById('docEditor');
        if (editor && document.activeElement === editor) paintToolbarState(editor);
      });
    }
  }

  function paintToolbarState() {
    const toolbar = document.getElementById('editorToolbar');
    if (!toolbar) return;
    toolbar.querySelectorAll('button[data-cmd]').forEach((button) => {
      const cmd = button.dataset.cmd;
      if (!cmd || cmd === 'formatBlock' || cmd === 'undo' || cmd === 'redo' || cmd === 'removeFormat') return;
      try {
        button.dataset.active = String(document.queryCommandState(cmd));
      } catch (error) {
        button.dataset.active = 'false';
      }
    });
  }

  /* ---------- редактор диаграмм ---------- */

  function mountDiagramEditor(panel, tab) {
    const type = tab.type;
    panel.innerHTML = `
      <div class="diagram-editor">
        <div class="diagram-toolbar">
          <span title="${type === 'plantuml' ? 'PlantUML' : 'Mermaid'}">Схема · исходный текст</span>
          <span class="spacer"></span>
          <button type="button" class="snippet-btn" data-template="choose">Выбрать шаблон</button>
          <button type="button" class="snippet-btn" data-preview="toggle" aria-controls="diagramPreview" aria-expanded="true">Скрыть предпросмотр</button>
          <button type="button" class="snippet-btn" data-render="now"><span aria-hidden="true">↻</span> Обновить</button>
        </div>
        <div class="diagram-split" id="diagramSplit">
          <textarea class="code-area" id="diagramCode" spellcheck="false" placeholder="${type === 'plantuml' ? '@startuml … @enduml' : 'flowchart TD …'}">${AppUI.esc(tab.content || '')}</textarea>
          <div class="preview-area" id="diagramPreview"></div>
        </div>
      </div>`;

    const code = document.getElementById('diagramCode');
    const preview = document.getElementById('diagramPreview');
    let renderTimer = null;

    const scheduleRender = () => {
      clearTimeout(renderTimer);
      renderTimer = setTimeout(() => AppUI.renderDiagram(preview, type, code.value), 700);
    };

    code.addEventListener('input', () => {
      tab.content = code.value;
      schedulePersist();
      scheduleRender();
    });

    /* Tab вставляет пробелы, а не уводит фокус */
    code.addEventListener('keydown', (event) => {
      if (event.key === 'Tab') {
        event.preventDefault();
        const start = code.selectionStart;
        const end = code.selectionEnd;
        code.value = code.value.slice(0, start) + '  ' + code.value.slice(end);
        code.selectionStart = code.selectionEnd = start + 2;
        tab.content = code.value;
        schedulePersist();
        scheduleRender();
      }
    });

    panel.querySelector('.diagram-toolbar').addEventListener('click', (event) => {
      const button = event.target.closest('button');
      if (!button) return;
      if (button.dataset.render) {
        AppUI.renderDiagram(preview, type, code.value);
        return;
      }
      if (button.dataset.preview) {
        const hidden = !preview.hidden;
        preview.hidden = hidden;
        document.getElementById('diagramSplit').classList.toggle('preview-hidden', hidden);
        button.textContent = hidden ? 'Показать предпросмотр' : 'Скрыть предпросмотр';
        button.setAttribute('aria-expanded', String(!hidden));
        if (!hidden) AppUI.renderDiagram(preview, type, code.value);
        return;
      }
      if (button.dataset.template) {
        AppUI.menu(button, DIAGRAM_TEMPLATES.map(template => ({
          id: template.id, label: template.label, onSelect: async () => {
            // Шаблон заменяет только текущую схему и сохраняет её формат.
            // Непустой код защищаем подтверждением: нейтральный пример не
            // должен незаметно уничтожить собственную работу пользователя.
            if (code.value.trim() && !await AppUI.confirm({ title: 'Заменить схему шаблоном?',
              text: 'Текущий исходный текст этой схемы будет заменён примером. Остальные документы и схемы сохранятся.',
              confirmText: 'Заменить', cancelText: 'Оставить мою схему', danger: true })) return;
            // Пока открыто подтверждение, можно сменить вкладку или аккаунт.
            // Отсоединённый редактор не должен сохранять устаревшие данные.
            if (!code.isConnected || !solution?.tabs.includes(tab)) return;
            code.value = template[type]; tab.content = code.value;
            clearTimeout(renderTimer); persist();
            AppUI.renderDiagram(preview, type, code.value);
          }
        })));
      }
    });

    AppUI.renderDiagram(preview, type, code.value);
  }

  /* ==================== отправка решения ==================== */

  function askSubmit() {
    if (reviewRunning || submitting) {
      AppUI.toast('Ревью уже идёт — дождитесь результата', 'warn');
      return;
    }
    const last = Store.lastAttempt(task.id);
    if (Api.serverPractice() && last?.server && last.status === 'in_review') {
      startServerPoll(last, { resume: true });
      return;
    }
    clearTimeout(saveTimer);
    persist();
    // Та же мера, что на сервере: символы всех вкладок вместе с разметкой.
    const size = solution.tabs.reduce((sum, t) => sum + String(t.content || '').length, 0);
    if (reviewLimits && size > reviewLimits.maxSolutionChars) {
      AppUI.toast(`Решение больше лимита: ${size.toLocaleString('ru-RU')} из ${reviewLimits.maxSolutionChars.toLocaleString('ru-RU')} символов во всех вкладках. Сократите его и отправьте снова.`, 'warn');
      return;
    }
    const own = Store.ownWork(solution.tabs, task.starterTabs);
    const almostEmpty = own.words < 20 && own.diagrams === 0;
    if (window.Api && Api.mode === 'server' && !Api.user) { offerLogin(!almostEmpty); return; }
    if (!almostEmpty) { submit(); return; }

    AppUI.confirm({
      title: 'Решение почти пустое',
      text: 'Вы написали меньше 20 слов и не меняли схемы. Отправить можно, но разбирать будет нечего.',
      confirmText: 'Всё равно отправить',
      cancelText: 'Продолжить писать'
    }).then((ok) => { if (ok) submit(); });
  }

  /** autoSubmit: после входа решение уйдёт на разбор само, второй раз нажимать «Отправить» не нужно. */
  async function offerLogin(autoSubmit = true) {
    persist();
    // Сессия истекла: аккаунт у человека уже есть, регистрацию не предлагаем.
    const expired = Boolean(Store.owner());
    const after = autoSubmit ? 'решение сразу уйдёт на разбор' : 'вы вернётесь к этой задаче';
    if (autoSubmit) Store.saveSubmitIntent(task.id);
    const ok = await AppUI.confirm(expired ? {
      title: 'Войдите ещё раз', text: `Сессия закончилась, черновик сохранён. После входа ${after}.`,
      confirmText: 'Войти', cancelText: 'Продолжить писать'
    } : {
      title: 'Зарегистрируйтесь, чтобы получить разбор',
      text: `Это бесплатно, нужны только email и пароль. Черновик сохранён: после регистрации ${after}.`,
      html: `<p>Уже есть аккаунт? <a href="${loginHref()}">Войти</a></p>`,
      confirmText: 'Зарегистрироваться', cancelText: 'Продолжить писать'
    });
    if (ok) window.location.href = loginHref(expired ? '' : 'register');
    else Store.clearSubmitIntent();
  }

  function submit() {
    // Вошли и сервер рядом — решение считает бэк (Фаза 2), иначе как раньше локально.
    if (window.Api && Api.serverPractice()) {
      serverSubmit();
      return;
    }
    if (window.Api && Api.mode !== 'embedded') {
      if (Api.mode === 'server') offerLogin();
      else AppUI.toast('Сервер недоступен. Черновик сохранён; отправьте его после восстановления связи.', 'warn');
      return;
    }
    const attempt = {
      id: 'att_' + Date.now().toString(36) + Math.random().toString(36).slice(2, 5),
      taskId: task.id,
      submittedAt: new Date().toISOString(),
      status: 'in_review',
      tabs: JSON.parse(JSON.stringify(solution.tabs)),
      review: null
    };
    Store.addAttempt(task.id, attempt);
    activeAttempt = attempt;
    renderAttempts();
    startReview(attempt, {});
  }

  /* ==================== отправка через бэк (Фаза 2) ==================== */

  async function serverSubmit() {
    if (submitting) return;
    submitting = true;
    // Отправляем весь комплект, включая неактивные вкладки. Новые названия
    // «Документ»/«Схема» упрощают UI, но типы doc/plantuml/mermaid и исходный
    // текст остаются прежними. Визуальная картинка в API не подставляется:
    // оба агента получают полное содержимое через серверный ReviewPipeline.
    let tabs = JSON.parse(JSON.stringify(solution.tabs));
    let version = task.version;
    const pending = Store.pendingSubmission(task.id);
    if (pending && JSON.stringify(pending.body) !== JSON.stringify({ taskId: task.id, tabs, taskVersion: version })) {
      const ok = await AppUI.confirm({ title: 'Восстановить предыдущую отправку?',
        text: 'Ответ сервера на прошлую отправку потерялся. Восстановим именно тот снимок решения; ваши новые правки останутся в черновике.',
        confirmText: 'Восстановить', cancelText: 'Продолжить писать' });
      if (!ok) { submitting = false; return; }
      tabs = pending.body.tabs; version = pending.body.taskVersion;
    }
    let res = null;
    try {
      res = await Api.submitReliable(task.id, tabs, version);
      window.AppAnalytics?.goal('solution_submitted');
    } catch (error) {
      // Восстановление уже попробовал api.js; повторный отказ не подменяем демо-оценкой.
      if (error && error.status === 401) {
        offerLogin();
        return;
      }
      // Бесплатные разборы закончились — предлагаем заявку на разовый пакет.
      if (error && error.status === 402) {
        if (window.Waitlist) Waitlist.open('quota');
        else AppUI.toast('Бесплатные разборы закончились. Оставьте заявку на пакет «Подготовка к собеседованию»', 'warn');
        return;
      }
      const code = error.body?.error;
      AppUI.toast(code === 'task_changed' ? 'Задача изменилась. Черновик сохранён; обновите страницу и проверьте новое условие.'
        : error.status === 413 ? 'Решение или контекст превышают лимит ревью. Сократите решение; черновик сохранён.'
        : code === 'pending_submission_changed' ? 'Есть предыдущая отправка. Нажмите отправку ещё раз, чтобы восстановить её.'
        : 'Ответ на отправку не получен. Повтор восстановит ту же попытку; черновик сохранён.', 'bad');
      return;
    } finally { submitting = false; }
    // Задача занимает место в бесплатной квоте с момента отправки, как и на сервере.
    const used = reviewLimits?.freeQuota?.usedTaskIds;
    if (used && !used.includes(task.id)) used.push(task.id);
    paintSubmitNote();
    attachServerAttempt(res, tabs);
    startServerPoll(activeAttempt, {});
  }

  function attachServerAttempt(res, tabs) {
    const attempt = {
      id: res.attemptId,
      taskId: task.id,
      submittedAt: res.submittedAt || new Date().toISOString(),
      status: 'in_review',
      tabs,
      review: null,
      server: true
    };
    if (!Store.attempts(task.id).some(a => a.id === attempt.id)) Store.addAttempt(task.id, attempt);
    activeAttempt = attempt;
    renderAttempts();
  }

  /** GET восстанавливает принятый запрос после перезагрузки; POST самопроизвольно не повторяется. */
  async function restoreServerSubmission() {
    const pending = Store.pendingSubmission(task.id);
    if (pending) {
      try {
        const saved = await Api.getSubmission(pending.key);
        if (!saved.attemptId || saved.taskId !== task.id) throw new Error('Неоднозначный ответ восстановления');
        attachServerAttempt(saved, pending.body.tabs);
        Store.clearPendingSubmission(task.id);
      } catch (error) { AppUI.toast('Есть незавершённая отправка. Кнопка отправки восстановит её с прежним ключом.', 'warn'); }
    }
    const history = await Api.listAttempts(task.id);
    const latest = history?.[0];
    if (latest && latest.attemptId !== Store.lastAttempt(task.id)?.id) {
      attachServerAttempt(latest, []);
    }
    // Разбор мог закончиться без этой вкладки: иначе готовый результат считается идущей проверкой и не даёт отправить новое решение.
    const last = Store.lastAttempt(task.id);
    if (last?.status === 'in_review' && last.id === latest?.attemptId && ['reviewed', 'failed'].includes(latest.status)) {
      try {
        const done = await Api.getAttempt(last.id);
        Store.updateAttempt(task.id, last.id, { status: done.status, review: done.review });
      } catch (error) { /* результат догрузит обычный опрос статуса */ }
    }
  }

  const SERVER_STAGE_LABELS = { system: 'В очереди', waiting: 'Ожидание повторной обработки', sa: 'Системный аналитик', arch: 'Архитектор', grading: 'Вердикт', done: 'Готово' };

  /* Polling статуса попытки: прогресс показывает воркер бэка. */
  function startServerPoll(attempt, options) {
    clearInterval(serverPollTimer);
    const generation = ++pollGeneration;
    reviewRunning = true;
    el.reviewProgressSection.classList.remove('hidden');
    el.reviewResultSection.classList.add('hidden');
    el.reviewResultSection.innerHTML = '';
    document.getElementById('rpAgents').innerHTML = '<p class="muted">Показываем текущую стадию обработки на сервере. После временного сбоя проверка продолжится автоматически.</p>';

    const bar = document.getElementById('reviewProgressBar');
    const label = document.getElementById('reviewProgressLabel');
    const submitBtn = document.getElementById('submitBtn');
    if (submitBtn) { submitBtn.disabled = true; submitBtn.textContent = 'Идёт ревью…'; }

    if (options && options.resume) {
      AppUI.toast('Ревью не завершилось в прошлый раз — проверяем статус на сервере', 'warn');
    }

    el.reviewProgressSection.scrollIntoView({ behavior: 'smooth', block: 'center' });

    let failures = 0;
    let polling = false;
    const pollTimer = serverPollTimer = setInterval(async () => {
      if (polling) return;
      polling = true;
      let state = null;
      try {
        state = await Api.getAttempt(attempt.id);
        if (generation !== pollGeneration) return;
        failures = 0;
      } catch (error) {
        failures += 1;
        if (failures >= 5) {
          clearInterval(pollTimer);
          reviewRunning = false;
          if (submitBtn) { submitBtn.disabled = false; submitBtn.textContent = 'Восстановить статус'; }
          el.reviewProgressSection.classList.add('hidden');
          AppUI.toast('Связь с сервером потеряна. Кнопка восстановит статус этой проверки.', 'warn');
        }
        return;
      } finally { polling = false; }
      if (generation !== pollGeneration || !task) return;
      const progress = Math.max(0, Math.min(100, state.progress || 0));
      bar.style.width = `${progress}%`;
      label.textContent = `${SERVER_STAGE_LABELS[state.stage] || 'Ревью'} · ${progress}%`;

      if (state.status === 'reviewed' && state.review) {
        clearInterval(pollTimer);
        reviewRunning = false;
        Store.updateAttempt(task.id, attempt.id, { status: 'reviewed', review: state.review });
        attempt.status = 'reviewed';
        attempt.review = state.review;
        activeAttempt = attempt;
        if (submitBtn) { submitBtn.disabled = false; submitBtn.textContent = 'Отправить ещё раз'; }
        renderAttempts();
        showReview(attempt);
        notifyReviewReady(state.review);
      } else if (state.status === 'failed') {
        clearInterval(pollTimer);
        reviewRunning = false;
        attempt.status = 'failed';
        Store.updateAttempt(task.id, attempt.id, { status: 'failed' });
        if (submitBtn) { submitBtn.disabled = false; submitBtn.textContent = 'Отправить решение'; }
        el.reviewProgressSection.classList.add('hidden');
        AppUI.toast('Ревью не удалось посчитать — попробуйте ещё раз', 'bad');
      }
    }, 1500);
  }

  /* ==================== процесс ревью ==================== */

  function renderProgressSkeleton() {
    const host = document.getElementById('rpAgents');
    const stages = ReviewEngine.stages;
    host.innerHTML = stages.map((stage) => {
      const persona = stage.id === 'sa' || stage.id === 'arch' ? ReviewEngine.agents[stage.id] : null;
      return `
        <div class="rp-agent" data-stage="${AppUI.esc(stage.id)}">
          <div class="rp-agent-head">
            ${persona
              ? `<span class="agent-avatar ${persona.id}">${AppUI.esc(persona.initials)}</span>`
              : '<span class="agent-avatar">⚙</span>'}
            <div>
              <div class="name">${AppUI.esc(persona ? persona.name : 'Подготовка')}</div>
              <div class="role">${AppUI.esc(persona ? persona.role : stage.label)}</div>
            </div>
          </div>
          <ul class="rp-steps">
            ${stage.steps.map((step, index) => `<li data-step="${index}" data-state="pending"><span class="mark">·</span><span>${AppUI.esc(step)}</span></li>`).join('')}
          </ul>
        </div>`;
    }).join('');
  }

  function startReview(attempt, options) {
    reviewRunning = true;
    el.reviewProgressSection.classList.remove('hidden');
    el.reviewResultSection.classList.add('hidden');
    el.reviewResultSection.innerHTML = '';
    renderProgressSkeleton();

    const bar = document.getElementById('reviewProgressBar');
    const label = document.getElementById('reviewProgressLabel');
    const submitBtn = document.getElementById('submitBtn');
    if (submitBtn) { submitBtn.disabled = true; submitBtn.textContent = 'Идёт ревью…'; }

    if (options && options.resume) {
      AppUI.toast('Ревью не завершилось в прошлый раз — запускаем снова', 'warn');
    }

    el.reviewProgressSection.scrollIntoView({ behavior: 'smooth', block: 'center' });

    ReviewEngine.runReview({
      task,
      tabs: attempt.tabs,
      fast: Boolean(options && options.fast),
      onEvent: (event) => {
        if (event.stageId === 'done') {
          bar.style.width = '100%';
          label.textContent = 'готово';
          return;
        }
        bar.style.width = `${event.progress}%`;
        label.textContent = `${event.stageLabel}: ${event.stepLabel}`;
        const card = document.querySelector(`.rp-agent[data-stage="${event.stageId}"]`);
        if (!card) return;
        const item = card.querySelector(`li[data-step="${event.stepIndex}"]`);
        if (!item) return;
        item.dataset.state = event.state;
        item.querySelector('.mark').textContent = event.state === 'done' ? '✓' : '·';
      }
    }).then((review) => {
      reviewRunning = false;
      Store.updateAttempt(task.id, attempt.id, { status: 'reviewed', review });
      attempt.status = 'reviewed';
      attempt.review = review;
      activeAttempt = attempt;
      if (submitBtn) { submitBtn.disabled = false; submitBtn.textContent = 'Отправить ещё раз'; }
      renderAttempts();
      showReview(attempt);
      notifyReviewReady(review);
    }).catch((error) => {
      reviewRunning = false;
      if (submitBtn) { submitBtn.disabled = false; submitBtn.textContent = 'Отправить решение'; }
      el.reviewProgressSection.classList.add('hidden');
      AppUI.toast('Не удалось завершить ревью: ' + (error && error.message ? error.message : error), 'bad');
    });
  }

  document.addEventListener('click', (event) => {
    const button = event.target.closest('#speedUpBtn'); // кнопка есть только в макете без сервера
    if (!button) return;
    button.disabled = true;
    button.textContent = 'Ускоряем…';
    /* перезапускаем с флагом fast: в макете это честнее, чем подделывать события */
    const attempt = Store.lastAttempt(task.id);
    if (attempt && attempt.status === 'in_review') {
      // Серверное ревью и так считается за ~секунду — ускорять нечего.
      Store.removeAttempt(task.id, attempt.id);
      startReview(Store.addAttempt(task.id, Object.assign({}, attempt, { id: 'att_' + Date.now().toString(36) })), { fast: true });
    }
  });

  /* ==================== показ ревью ==================== */

  function notifyReviewReady(review) {
    if (Store.isDemoReview(review)) {
      AppUI.toast('Решение сохранено без оценки: проверка ИИ недоступна.', 'warn');
    } else {
      AppUI.toast(`Ревью готово: ${review.grade.label} · ${review.grade.score}/100`, review.grade.code >= 4 ? 'ok' : 'warn');
    }
  }

  async function showReview(attempt) {
    if (attempt.server) {
      const owner = Store.owner();
      try {
        const fresh = await Api.getAttempt(attempt.id);
        if (Store.owner() !== owner || !task) return;
        if (fresh.review) { attempt.review = fresh.review; attempt.status = fresh.status; Store.updateAttempt(task.id, attempt.id, { review: fresh.review, status: fresh.status }); }
      } catch (error) { AppUI.toast('Не удалось обновить ревью. Сохранённая копия может быть устаревшей.', 'warn'); }
    }
    el.reviewProgressSection.classList.add('hidden');
    activeAttempt = attempt;
    renderReview(attempt);
    window.AppAnalytics?.goal('review_open');
    renderAttempts();
    requestAnimationFrame(() => {
      el.reviewResultSection.scrollIntoView({ behavior: 'smooth', block: 'start' });
    });
  }

  function gradeMeter(code) {
    return `<div class="grade-meter">${[1, 2, 3, 4, 5].map((n) => `<i class="${n <= code ? 'on-' + code : ''}"></i>`).join('')}</div>`;
  }

  function renderReview(attempt) {
    const review = attempt.review;
    if (!review) return;
    const grade = review.grade;
    const stats = review.stats;
    const demo = Store.isDemoReview(review);

    el.reviewResultSection.classList.remove('hidden');
    el.reviewResultSection.innerHTML = `
      <div class="panel">
        <div class="panel-head">
          <p class="panel-title">Ответ на решение · ${AppUI.esc(attempt.submittedAt ? AppUI.dateTime(attempt.submittedAt) : '')}</p>
          ${demo ? '' : `<span class="badge">${String(review.engine).includes('human') ? 'Проверено методистом' : 'Разбор ИИ'}</span>`}
        </div>

        ${demo ? `
        <div class="verdict-head">
          <h3 class="verdict-label">Решение сохранено, но ещё не проверено</h3>
          <p class="verdict-summary mt-16">Проверка ИИ в этом режиме недоступна. Пока можно сравнить свой ответ с эталоном.</p>
        </div>` : `
        ${review.correctionReason ? `<p class="info-box">Причина исправления: ${AppUI.esc(review.correctionReason)}</p>` : ''}

        <!-- вердикт -->
        <div class="verdict-head">
          <div class="verdict-top">
            <div>
              <div class="mono" style="font-size:10.5px;letter-spacing:.12em;color:var(--dim);margin-bottom:6px">ВЕРДИКТ</div>
              <div class="verdict-label">${AppUI.esc(grade.headline)}</div>
              <div class="row" style="gap:10px;flex-wrap:wrap;margin-top:6px">
                <span class="badge badge-${grade.tone === 'accent' ? 'accent' : grade.tone === 'ok' ? 'ok' : grade.tone === 'warn' ? 'warn' : 'bad'}">${AppUI.esc(grade.label)}</span>
              </div>
            </div>
            <div style="margin-left:auto;text-align:right">
              <div class="verdict-grade" style="color:var(--${grade.tone === 'accent' ? 'accent' : grade.tone === 'ok' ? 'ok' : grade.tone === 'warn' ? 'warn' : 'bad'})">${grade.score}</div>
              <div class="mono" style="font-size:10.5px;color:var(--dim);letter-spacing:.08em">КАЧЕСТВО РЕШЕНИЯ</div>
            </div>
          </div>
          ${gradeMeter(grade.code)}
          <p class="verdict-summary mt-16">${AppUI.esc(review.summary)}</p>

          <div class="crit-card">
            <h5>Почему такая оценка</h5>
            ${review.why.map((line) => `<div class="crit-row" style="border:0;padding:4px 0"><span class="grow">${AppUI.esc(line)}</span></div>`).join('')}
          </div>

          <div class="verdict-stats">
            <div class="vstat"><span class="k">Объём решения</span><span class="v">${stats.words} слов · ${stats.tabs} вкладок</span></div>
            <div class="vstat"><span class="k">Диаграмм</span><span class="v">${stats.diagramTabs}</span></div>
            <div class="vstat"><span class="k">Попытка</span><span class="v">${Store.attempts(task.id).indexOf(attempt) + 1} из ${Store.attempts(task.id).length}</span></div>
          </div>
        </div>

        <!-- агенты -->
        ${review.agents.map(renderAgent).join('')}

        <!-- рубрика -->
        <div class="review-agent">
          <div class="ra-head">
            <span class="ra-avatar" style="color:var(--accent);background:var(--accent-soft);border-color:rgba(211,242,106,.35)">РБ</span>
            <div>
              <div class="ra-name">Разбор по критериям задачи</div>
              <div class="ra-role">что учтено и что нет — с подтверждением из вашего текста</div>
            </div>
          </div>
          <div class="crit-card" style="margin-top:0">
            ${review.criteria.map((c) => {
              const cls = c.state === 'hit' ? 'hit' : c.state === 'partial' ? 'miss' : 'crit';
              const label = c.state === 'hit' ? 'учтено' : c.state === 'partial' ? 'частично' : 'не учтено';
              return `
                <div class="crit-row">
                  <span class="state ${cls}">${label}</span>
                  <span class="grow">
                    <span style="color:var(--text)">${AppUI.esc(c.title)}</span>
                    ${c.state === 'hit' && c.evidence ? `<div class="why">В решении: «${AppUI.esc(c.evidence)}»</div>` : ''}
                    ${c.state !== 'hit' && c.why ? `<div class="why">Почему важно: ${AppUI.esc(c.why)}</div>` : ''}
                  </span>
                  <span class="badge" style="align-self:flex-start">${typeof c.weightValue === 'number' ? `вес ${c.weightValue}` : c.weight === 'high' ? 'ключевой' : c.weight === 'mid' ? 'важный' : 'плюс'}</span>
                </div>`;
            }).join('')}
          </div>
        </div>`}

        <!-- что дальше -->
        <div class="review-foot">
          ${!demo && review.recommendations && review.recommendations.length ? `
            <div class="grow">
              <div class="mono" style="font-size:10.5px;color:var(--dim);letter-spacing:.1em;margin-bottom:8px">ЧТО ПОТРЕНИРОВАТЬ ДАЛЬШЕ</div>
              <div class="row" style="gap:8px;flex-wrap:wrap">
                ${review.recommendations.map((rec) => `<a class="btn btn-ghost btn-sm" href="task.html?id=${AppUI.esc(rec.id)}">${AppUI.esc(rec.title.slice(0, 44))}${rec.title.length > 44 ? '…' : ''} · ${AppUI.esc(Store.level(rec.level).name)}</a>`).join('')}
              </div>
            </div>` : '<div class="grow"></div>'}
          <span class="note">${demo ? 'сохранено' : 'ревью'} ${AppUI.timeAgo(attempt.submittedAt)}</span>
          ${attempt.server ? '<button class="btn btn-ghost btn-sm" type="button" id="taskContextBtn">Условие этой попытки</button>' : ''}
          ${attempt.server && !demo ? '<button class="btn btn-ghost btn-sm" type="button" id="reviewHistoryBtn">История исправлений</button>' : ''}
          ${demo ? '' : '<button class="btn btn-ghost btn-sm" type="button" id="complainBtn">Оспорить</button>'}
          <button class="btn btn-outline btn-sm" type="button" id="openAuthorBtn">Смотреть эталон</button>
          <button class="btn btn-primary btn-sm" type="button" id="resubmitBtn">${demo ? 'Вернуться к решению' : 'Доработать и отправить снова'}</button>
        </div>
      </div>`;

    document.getElementById('reviewHistoryBtn')?.addEventListener('click', async () => {
      try {
        const history = await Api.reviewRevisions(attempt.id);
        AppUI.modal({ title: 'История ревью', wide: true, html: history.map(r => Store.isDemoReview(r.result)
          ? `<h3>Версия ${r.revision} · без оценки</h3><p>Проверка ИИ была недоступна.</p>`
          : `<h3>Версия ${r.revision} · ${r.result.grade.score}/100</h3><p>${AppUI.esc(r.actorName || 'Автоматическая проверка')} · ${AppUI.esc(AppUI.dateTime(r.createdAt))}</p><p>${AppUI.esc(r.reason || 'Исходный результат')}</p><p>${AppUI.esc(r.result.summary)}</p><ul>${(r.result.criteria || []).map(c => `<li>${AppUI.esc(c.title)}: ${AppUI.esc(c.state)}</li>`).join('')}</ul>`).join('') });
      } catch (error) { AppUI.toast('Не удалось загрузить историю исправлений.', 'warn'); }
    });

    document.getElementById('taskContextBtn')?.addEventListener('click', async () => {
      try {
        const snapshot = await Api.getTaskContext(attempt.id);
        const s = snapshot.statement || {};
        const list = values => `<ul>${(values || []).map(v => `<li>${AppUI.esc(v)}</li>`).join('')}</ul>`;
        AppUI.modal({ title: snapshot.title + ' · версия ' + snapshot.version, wide: true,
          html: `<p>${AppUI.esc(s.brief)}</p><h3>Цель</h3><p>${AppUI.esc(s.goal)}</p><h3>Контекст</h3>${list(s.context)}<h3>Входные данные</h3>${list(s.inputs)}<h3>Что сдать</h3>${list(s.deliverables)}<h3>Ограничения</h3>${list(s.constraints)}<h3>Критерии этой проверки</h3>${list((snapshot.rubric || []).map(c => c.title + ' · вес ' + (c.weightValue ?? c.weight)))}` });
      } catch (error) { AppUI.toast(error.status === 404 ? 'Для старой попытки снимок условия не сохранялся.' : 'Не удалось загрузить условие попытки.', 'warn'); }
    });

    document.getElementById('resubmitBtn').addEventListener('click', () => {
      window.scrollTo({ top: 0, behavior: 'smooth' });
      setTimeout(() => {
        const panel = document.querySelector('.pane[aria-label="Ваше решение"]');
        if (panel) panel.scrollIntoView({ behavior: 'smooth', block: 'center' });
        const editor = document.getElementById('docEditor');
        if (editor) editor.focus();
        if (!demo) AppUI.toast('Поправьте решение по замечаниям и отправьте ещё раз — сравним попытки', 'ok');
      }, 400);
    });

    document.getElementById('openAuthorBtn').addEventListener('click', () => {
      const fold = document.getElementById('authorFold');
      if (!fold) return;
      fold.open = true;
      mountAuthorSolution();
      fold.scrollIntoView({ behavior: 'smooth', block: 'center' });
    });

    /* Оспаривание ревью (UC-S08): жалоба уходит в очередь методиста.
       Работает только для серверных попыток — у локальных нет attemptId бэка. */
    document.getElementById('complainBtn')?.addEventListener('click', async () => {
      if (!window.Api || !Api.serverPractice() || !attempt.server) {
        AppUI.toast('Оспорить можно ревью из аккаунта: войдите и отправьте решение ещё раз', 'warn');
        return;
      }
      const reason = window.prompt('Что не так с ревью? Напишите причину (минимум 10 символов) — методист разберёт жалобу.');
      if (reason === null) return;
      if (reason.trim().length < 10) {
        AppUI.toast('Причина слишком короткая — нужно хотя бы 10 символов', 'warn');
        return;
      }
      try {
        await Api.fileComplaint(attempt.id, reason.trim(), attempt.review.revision || 1);
        AppUI.toast('Жалоба отправлена методисту', 'ok');
      } catch (error) {
        AppUI.toast('Не удалось отправить жалобу: ' + (error && error.message ? error.message : error), 'bad');
      }
    });
  }

  function renderAgent(agent) {
    return `
      <div class="review-agent ${AppUI.esc(agent.id)}">
        <div class="ra-head">
          <span class="ra-avatar ${AppUI.esc(agent.id)}">${AppUI.esc(agent.initials)}</span>
          <div>
            <div class="ra-name">${AppUI.esc(agent.name)}</div>
            <div class="ra-role">Агент · ${AppUI.esc(agent.role)}</div>
          </div>
          <div class="ra-score">
            <div class="num">${agent.score.toFixed(1)}</div>
            <div class="lbl">оценка / 10</div>
          </div>
        </div>

        <div class="row mb-16" style="gap:6px;flex-wrap:wrap">
          <span class="badge">покрыто ${agent.coverage}% моей зоны</span>
          ${agent.checks.map((c) => `<span class="chip">${AppUI.esc(c)}</span>`).join('')}
        </div>

        <div class="ra-cols">
          <div class="ra-block good">
            <h5><span class="dot"></span>Что учтено</h5>
            <ul class="ra-list">
              ${agent.covered.length
                ? agent.covered.map((item) => `<li><span class="ico">✓</span><span><strong>${AppUI.esc(item.title)}.</strong> ${AppUI.esc(item.detail)}</span></li>`).join('')
                : '<li><span class="ico">−</span><span class="muted">Пока не за что зацепиться: решение слишком общее. Начните со структуры ответа.</span></li>'}
            </ul>
          </div>
          <div class="ra-block miss">
            <h5><span class="dot"></span>Что не учтено</h5>
            <ul class="ra-list">
              ${agent.missed.length
                ? agent.missed.map((item) => `<li><span class="ico ${item.critical ? 'crit' : ''}">${item.critical ? '!' : '−'}</span><span><strong>${AppUI.esc(item.title)}.</strong> ${AppUI.esc(item.why || '')}${item.state === 'partial' ? ' <span class="dim">(затронуто, но не раскрыто)</span>' : ''}</span></li>`).join('')
                : '<li><span class="ico">✓</span><span class="muted">Существенных пробелов в моей зоне не нашлось.</span></li>'}
            </ul>
          </div>
        </div>

        <div class="ra-narrative">
          <span class="lbl">${agent.id === 'sa' ? 'Разбор аналитика' : 'Разбор архитектора'}</span>
          ${AppUI.esc(agent.narrative)}
        </div>

        ${agent.improve.length ? `
          <div class="crit-card">
            <h5>Как усилить</h5>
            ${agent.improve.map((item) => `<div class="crit-row"><span class="grow"><span style="color:var(--text)">${AppUI.esc(item.title)}</span><div class="why">${AppUI.esc(item.detail)}</div></span></div>`).join('')}
          </div>` : ''}

        ${agent.questions.length ? `
          <div class="ra-questions crit-card">
            <h5>Что бы вас спросили на собеседовании</h5>
            <ol>${agent.questions.map((q) => `<li>${AppUI.esc(q)}</li>`).join('')}</ol>
          </div>` : ''}
      </div>`;
  }

  /* ==================== история попыток ==================== */

  function renderAttempts() {
    const attempts = Store.attempts(task.id);
    if (!attempts.length) {
      el.attemptsSection.classList.add('hidden');
      el.attemptsSection.innerHTML = '';
      return;
    }
    el.attemptsSection.classList.remove('hidden');
    el.attemptsSection.innerHTML = `
      <div class="panel">
        <div class="panel-head">
          <p class="panel-title">История попыток · ${attempts.length}</p>
        </div>
        <div class="panel-body" style="padding:12px">
          ${attempts.slice().reverse().map((attempt) => {
            const isActive = activeAttempt && attempt.id === activeAttempt.id;
            const demo = Store.isDemoReview(attempt.review);
            const grade = !demo && attempt.review ? attempt.review.grade : null;
            return `
              <div class="plan-item" style="margin-bottom:6px;${isActive ? 'border-color:rgba(211,242,106,.4)' : ''}">
                <span class="n">${AppUI.esc(AppUI.dateTime(attempt.submittedAt))}</span>
                <div>
                  <div class="t">${demo ? 'Решение сохранено · без оценки' : grade ? AppUI.esc(grade.label) : attempt.status === 'failed' ? 'Не удалось проверить' : 'Ревью в процессе…'}</div>
                  <div class="s">${attempt.tabs.length} ${AppUI.plural(attempt.tabs.length, ['вкладка', 'вкладки', 'вкладок'])}${isActive ? ' · сейчас открыта' : ''}</div>
                </div>
                <span class="row" style="gap:8px">
                  ${grade ? `<span class="badge badge-${grade.tone === 'accent' ? 'accent' : grade.tone === 'ok' ? 'ok' : grade.tone === 'warn' ? 'warn' : 'bad'}">${grade.score}/100</span>` : ''}
                  ${attempt.status === 'reviewed' ? `<button class="btn btn-ghost btn-sm" type="button" data-show-attempt="${AppUI.esc(attempt.id)}">Показать</button>` : ''}
                </span>
              </div>`;
          }).join('')}
        </div>
      </div>`;

    el.attemptsSection.querySelectorAll('[data-show-attempt]').forEach((button) => {
      button.addEventListener('click', () => {
        const attempt = Store.attempts(task.id).find((a) => a.id === button.dataset.showAttempt);
        if (attempt) showReview(attempt);
      });
    });
  }

  /* ==================== похожие задачи ==================== */

  function renderRelated() {
    const all = Store.tasks();
    const tags = new Set(task.tags || []);
    const related = all
      .filter((t) => t.id !== task.id)
      .map((t) => ({ t, overlap: (t.tags || []).filter((tag) => tags.has(tag)).length }))
      .filter((item) => item.overlap > 0)
      .sort((a, b) => b.overlap - a.overlap)
      .slice(0, 4);

    if (!related.length) {
      el.relatedSection.innerHTML = '';
      return;
    }

    el.relatedSection.innerHTML = `
      <div class="panel">
        <div class="panel-head">
          <p class="panel-title">Похожие задачи</p>
          <a class="link-btn" href="catalog.html">весь каталог →</a>
        </div>
        <div class="collection-tasks">
          ${related.map(({ t }) => `
            <a class="collection-task" href="task.html?id=${AppUI.esc(t.id)}">
              <span class="task-status" data-state="${AppUI.esc((AppUI.statusMeta[Store.status(t.id)] || {}).state || 'new')}">${(AppUI.statusMeta[Store.status(t.id)] || {}).icon || ''}</span>
              <span>${AppUI.esc(t.title)}</span>
              <span class="lvl">${AppUI.levelBadge(t.level)}</span>
            </a>`).join('')}
        </div>
      </div>`;
  }
})();
