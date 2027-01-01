/* ============================================================
   catalog.js — каталог задач: фильтры, поиск, сортировка
   Состояние фильтров синхронизируется с URL, чтобы на каталог
   можно было ссылаться (например, из результата диагностики).
   ============================================================ */

(function () {
  const STATUS_LIST = [
    { id: 'new', label: 'Не начато' },
    { id: 'draft', label: 'Есть черновик' },
    { id: 'review', label: 'Отправлено на ревью' },
    { id: 'reviewed', label: 'Ревью получено' }
  ];

  const LEVEL_ORDER = { easy: 1, medium: 2, hard: 3 };

  const state = {
    q: '',
    levels: new Set(),
    tags: new Set(),
    collections: new Set(),
    statuses: new Set(),
    sort: 'recommended',
    openCategory: null
  };

  function readUrl() {
    const params = new URLSearchParams(window.location.search);
    state.q = params.get('q') || '';
    state.sort = params.get('sort') || 'recommended';
    (params.get('level') || '').split(',').filter(Boolean).forEach((v) => state.levels.add(v));
    (params.get('tag') || '').split(',').filter(Boolean).forEach((v) => state.tags.add(v));
    (params.get('collection') || '').split(',').filter(Boolean).forEach((v) => state.collections.add(v));
    (params.get('status') || '').split(',').filter(Boolean).forEach((v) => state.statuses.add(v));
  }

  function writeUrl() {
    const params = new URLSearchParams();
    if (state.q) params.set('q', state.q);
    if (state.levels.size) params.set('level', [...state.levels].join(','));
    if (state.tags.size) params.set('tag', [...state.tags].join(','));
    if (state.collections.size) params.set('collection', [...state.collections].join(','));
    if (state.statuses.size) params.set('status', [...state.statuses].join(','));
    if (state.sort !== 'recommended') params.set('sort', state.sort);
    const query = params.toString();
    const url = window.location.pathname + (query ? '?' + query : '');
    window.history.replaceState(null, '', url);
  }

  /* ---------- наборы задач по критериям ---------- */

  function tagUsage() {
    const usage = new Map();
    Store.tasks().forEach((task) => {
      (task.tags || []).forEach((tag) => usage.set(tag, (usage.get(tag) || 0) + 1));
    });
    return usage;
  }

  function matches(task) {
    const dict = Store.dictionaries();
    const activeTags = new Set(dict.tags.filter((t) => t.active !== false).map((t) => t.id));

    if (state.levels.size && !state.levels.has(task.level)) return false;

    if (state.tags.size) {
      const taskTags = (task.tags || []).filter((t) => activeTags.has(t));
      const has = [...state.tags].some((tag) => taskTags.includes(tag));
      if (!has) return false;
    }

    if (state.collections.size) {
      const inAny = [...state.collections].some((id) => {
        const collection = Store.collection(id);
        return collection && (collection.taskIds || []).includes(task.id);
      });
      if (!inAny) return false;
    }

    if (state.statuses.size && !state.statuses.has(Store.status(task.id))) return false;

    if (state.q) {
      const q = state.q.toLowerCase();
      const tagNames = (task.tags || []).map((id) => (Store.tag(id).name || '').toLowerCase());
      const collectionNames = Store.collectionsOfTask(task.id).map((c) => c.name.toLowerCase());
      const haystack = [task.title, task.statement.brief, ...tagNames, ...collectionNames]
        .join(' ').toLowerCase();
      if (!haystack.includes(q)) return false;
    }

    return true;
  }

  function sortTasks(list) {
    const sorted = list.slice();
    switch (state.sort) {
      case 'level-asc':
        sorted.sort((a, b) => (LEVEL_ORDER[a.level] || 9) - (LEVEL_ORDER[b.level] || 9));
        break;
      case 'level-desc':
        sorted.sort((a, b) => (LEVEL_ORDER[b.level] || 0) - (LEVEL_ORDER[a.level] || 0));
        break;
      case 'popular':
        sorted.sort((a, b) => (b.attempts || 0) - (a.attempts || 0));
        break;
      case 'solved':
        sorted.sort((a, b) => (b.solvedRate || 0) - (a.solvedRate || 0));
        break;
      case 'title':
        sorted.sort((a, b) => a.title.localeCompare(b.title, 'ru'));
        break;
      default: {
        const statusRank = { new: 0, draft: 1, review: 2, reviewed: 3 };
        sorted.sort((a, b) => {
          const sa = statusRank[Store.status(a.id)] ?? 9;
          const sb = statusRank[Store.status(b.id)] ?? 9;
          if (sa !== sb) return sa - sb;
          const la = LEVEL_ORDER[a.level] || 9;
          const lb = LEVEL_ORDER[b.level] || 9;
          if (la !== lb) return la - lb;
          return Api.mode === 'embedded' ? (b.solvedRate || 0) - (a.solvedRate || 0) : a.title.localeCompare(b.title, 'ru');
        });
      }
    }
    return sorted;
  }

  /* ---------- рендер фильтров ---------- */

  /** Подборки на виду: один клик собирает задачи темы, повторный возвращает все. */
  function renderCollectionTabs() {
    const ids = new Set(Store.tasks().map((task) => task.id));
    const collections = Store.dictionaries().collections
      .map((c) => ({ ...c, count: (c.taskIds || []).filter((id) => ids.has(id)).length }))
      .filter((c) => c.active !== false && c.count);
    const button = (id, name, count, on) =>
      `<button type="button" class="tag-filter" data-collection="${AppUI.esc(id)}" aria-pressed="${on}">${AppUI.esc(name)} <span class="count">${count}</span></button>`;
    document.getElementById('collectionTabs').innerHTML = button('', 'Все задачи', ids.size, !state.collections.size)
      + collections.map((c) => button(c.id, c.name, c.count, state.collections.has(c.id))).join('');
  }

  function renderLevelFilters() {
    const levels = Store.dictionaries().levels.filter((l) => l.active !== false);
    document.getElementById('levelFilters').innerHTML = [{ id: '', name: 'Любая' }, ...levels].map((level) =>
      `<button type="button" data-level="${AppUI.esc(level.id)}" aria-pressed="${level.id ? state.levels.has(level.id) : !state.levels.size}">${AppUI.esc(level.id ? AppUI.taskLevelName(level) : level.name)}</button>`).join('');
  }

  function renderStatusFilters() {
    const host = document.getElementById('statusFilters');
    host.innerHTML = STATUS_LIST.map((item) => {
      const count = Store.tasks().filter((t) => Store.status(t.id) === item.id).length;
      const checked = state.statuses.has(item.id);
      return `
        <label class="filter-option" data-on="${checked}">
          <input type="checkbox" data-status="${AppUI.esc(item.id)}" ${checked ? 'checked' : ''}>
          <span>${AppUI.esc(item.label)}</span>
          <span class="count">${count}</span>
        </label>`;
    }).join('');

    host.querySelectorAll('input[data-status]').forEach((input) => {
      input.addEventListener('change', () => {
        const id = input.dataset.status;
        if (input.checked) state.statuses.add(id); else state.statuses.delete(id);
        update();
      });
    });
  }

  function renderTagFilters() {
    const dict = Store.dictionaries();
    const usage = tagUsage();
    const catHost = document.getElementById('tagCategories');

    const activeTags = dict.tags.filter((t) => t.active !== false);
    const categories = dict.tagCategories.filter((cat) => activeTags.some((t) => t.category === cat.id));

    catHost.innerHTML = categories.map((cat) => {
      const open = state.openCategory === cat.id;
      const tags = activeTags.filter((t) => t.category === cat.id);
      const selectedInCat = tags.filter((t) => state.tags.has(t.id)).length;
      return `
        <details class="fold" ${open ? 'open' : ''} data-category="${AppUI.esc(cat.id)}" style="margin-top:6px">
          <summary style="padding:8px 10px;font-size:12.5px">
            ${AppUI.esc(cat.name)}
            ${selectedInCat ? `<span class="badge badge-accent" style="margin-left:auto">${selectedInCat}</span>` : ''}
          </summary>
          <div class="fold-body" style="padding:6px 10px 12px">
            <div class="tag-cloud">
              ${tags.map((tag) => `
                <button type="button" class="tag-filter" data-tag="${AppUI.esc(tag.id)}" aria-pressed="${state.tags.has(tag.id)}">
                  ${AppUI.esc(tag.name)}
                  <span class="count">${usage.get(tag.id) || 0}</span>
                </button>`).join('')}
            </div>
          </div>
        </details>`;
    }).join('');

    document.querySelectorAll('[data-tag]').forEach((button) => {
      button.addEventListener('click', () => {
        const id = button.dataset.tag;
        if (state.tags.has(id)) state.tags.delete(id); else state.tags.add(id);
        update();
      });
    });

    document.querySelectorAll('details[data-category]').forEach((details) => {
      details.addEventListener('toggle', () => {
        state.openCategory = details.open ? details.dataset.category : null;
      });
    });
  }

  function renderActiveFilters() {
    const host = document.getElementById('activeFilters');
    const chips = [];

    // Поиск, подборка и сложность видны в самих полях: повторяем здесь только то, что спрятано в «Ещё фильтры».
    state.tags.forEach((id) => chips.push({ label: Store.tag(id).name, clear: () => state.tags.delete(id) }));
    state.statuses.forEach((id) => {
      const item = STATUS_LIST.find((s) => s.id === id);
      chips.push({ label: item ? item.label : id, clear: () => state.statuses.delete(id) });
    });

    host.classList.toggle('hidden', !chips.length);
    host.innerHTML = chips.map((chip, index) => `<button type="button" class="tag-filter" data-chip="${index}" aria-pressed="true">${AppUI.esc(chip.label)} <span class="count">×</span></button>`).join('');
    host.querySelectorAll('[data-chip]').forEach((button) => {
      button.addEventListener('click', () => {
        chips[Number(button.dataset.chip)].clear();
        update();
      });
    });
  }

  /* ---------- рендер списка ---------- */

  /** Состояние пишем словами и только когда оно есть: у нетронутой задачи говорить не о чем. */
  function statusText(taskId) {
    const meta = AppUI.statusMeta[Store.status(taskId)] || AppUI.statusMeta.new;
    const grade = Store.bestGrade(taskId);
    if (grade) return `<span class="state-done">Лучший разбор: ${grade} из 100</span>`;
    return meta.state === 'new' ? '' : `<span class="state-${meta.state}">${AppUI.esc(meta.label)}</span>`;
  }

  function renderList() {
    const all = Store.tasks();
    const filtered = sortTasks(all.filter(matches));
    const host = document.getElementById('taskRows');
    const empty = document.getElementById('emptyState');

    const filtering = filtered.length !== all.length;
    document.getElementById('resultCount').textContent = filtering
      ? `Показано ${filtered.length} из ${all.length}`
      : `${all.length} ${AppUI.plural(all.length, ['задача', 'задачи', 'задач'])}`;
    document.getElementById('resetFilters').classList.toggle('hidden', !filtering);

    if (!filtered.length) {
      host.innerHTML = '';
      empty.innerHTML = `
        <div class="empty-state">
          <h2>Ничего не нашлось</h2>
          <p class="muted" style="margin-bottom:16px">Попробуйте другую подборку или сложность.</p>
          <button class="btn btn-ghost" type="button" id="emptyReset">Сбросить фильтры</button>
        </div>`;
      document.getElementById('emptyReset').addEventListener('click', resetAll);
      return;
    }

    empty.innerHTML = '';

    host.innerHTML = filtered.map((task) => {
      // Задача бывает в нескольких подборках: подписываем той, которую человек выбрал.
      const own = Store.collectionsOfTask(task.id);
      const topic = own.find((c) => state.collections.has(c.id)) || own[0];
      return `
        <a class="task-row" href="task.html?id=${AppUI.esc(task.id)}">
          <span class="task-title">${AppUI.esc(task.title)}</span>
          <span class="task-sub">${topic ? `<span>${AppUI.esc(topic.name)}</span>` : ''}<span>${task.timeMin} мин</span>${statusText(task.id)}</span>
          <span class="level ${AppUI.esc(Store.level(task.level).cssClass || '')}">${AppUI.esc(AppUI.taskLevelName(Store.level(task.level)))}</span>
        </a>`;
    }).join('');
  }

  function renderProgress() {
    const tasks = Store.tasks();
    document.getElementById('levelProgress').innerHTML = Store.dictionaries().levels.filter((l) => l.active !== false).map((level) => {
      const own = tasks.filter((t) => t.level === level.id);
      const done = own.filter((t) => Store.status(t.id) === 'reviewed').length;
      return own.length ? `
        <div class="level-progress">
          <span>${AppUI.esc(AppUI.taskLevelName(level))}</span><span>${done} из ${own.length}</span>
          <i style="--v:${done / own.length * 100}%;--c:var(--lvl-${AppUI.esc(level.id)}, var(--accent))"></i>
        </div>` : '';
    }).join('');
  }

  /* ---------- общий цикл ---------- */

  function update() {
    writeUrl();
    renderLevelFilters();
    renderCollectionTabs();
    renderStatusFilters();
    renderTagFilters();
    renderActiveFilters();
    renderList();
    renderProgress();
  }

  function resetAll() {
    state.q = '';
    state.levels.clear();
    state.tags.clear();
    state.collections.clear();
    state.statuses.clear();
    state.sort = 'recommended';
    const search = document.getElementById('searchInput');
    if (search) search.value = '';
    const sort = document.getElementById('sortSelect');
    if (sort) sort.value = 'recommended';
    update();
  }

  document.addEventListener('DOMContentLoaded', async () => {
    if (window.Api) await Api.ready;
    AppUI.mountHeader('catalog');
    AppUI.mountFooter();
    readUrl();

    const search = document.getElementById('searchInput');
    search.value = state.q;
    search.addEventListener('input', AppUI.debounce(() => {
      state.q = search.value.trim();
      update();
    }, 220));

    const sort = document.getElementById('sortSelect');
    if (Api.mode !== 'embedded') {
      sort.querySelectorAll('[value="popular"], [value="solved"]').forEach(option => option.remove());
      if (['popular', 'solved'].includes(state.sort)) state.sort = 'recommended';
    }
    sort.value = state.sort;
    sort.addEventListener('change', () => {
      state.sort = sort.value;
      update();
    });

    document.getElementById('resetFilters').addEventListener('click', resetAll);
    document.getElementById('collectionTabs').addEventListener('click', (event) => {
      const button = event.target.closest('[data-collection]');
      if (!button) return;
      const id = button.dataset.collection;
      const same = state.collections.size === 1 && state.collections.has(id);
      state.collections.clear();
      if (id && !same) state.collections.add(id);
      update();
      document.querySelector(`#collectionTabs [data-collection="${CSS.escape(id)}"]`)?.focus();
    });
    document.getElementById('levelFilters').addEventListener('click', (event) => {
      const button = event.target.closest('[data-level]');
      if (!button) return;
      const id = button.dataset.level;
      state.levels.clear();
      if (id) state.levels.add(id);
      update();
      // Кнопки перерисованы: возвращаем фокус, чтобы с клавиатуры можно было идти дальше.
      document.querySelector(`#levelFilters [data-level="${id}"]`)?.focus();
    });
    // Первый рендер ждёт Api: если рядом поднят backend, каталог приедет из Postgres.
    update();
    // На телефоне подборки листаются вбок: пришли по ссылке — показываем выбранную.
    document.querySelector('#collectionTabs [aria-pressed="true"]')?.scrollIntoView({ block: 'nearest', inline: 'center' });
  });
})();
