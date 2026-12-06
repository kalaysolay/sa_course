/* Библиотека учебных данных. Редактор хранит новые версии отдельно от закреплённых. */
(function () {
  const root = '/api/admin/fixtures';
  const { esc, path, errorText, fieldErrors } = CourseLessons;
  const params = new URLSearchParams(location.search);
  const typeName = kind => kind === 'sql' ? 'SQL' : 'REST';
  const example = {
    rest: { applications: [{ id: 1, client: 'Анна', product: 'GYM', status: 'NEW' }], attachments: [] },
    sql: { tables: [{ name: 'applications',
      columns: [{ name: 'id', type: 'integer', nullable: false }, { name: 'client', type: 'text', nullable: false }],
      primaryKey: ['id'], rows: [[1, 'Анна']] }] }
  };
  let host, status, dirty = false, busy = false;
  let draft, lastRevision;
  // Родительский редактор проверяет несохранённые данные перед закрытием окна.
  window.PracticeData = { canClose: () => {
    if (busy) { display('Дождитесь завершения сохранения.'); return false; }
    return !dirty || window.confirm('Данные ещё не сохранены. Закрыть без сохранения?');
  } };
  const keys = new Map();
  const embedded = params.get('embedded') === '1' && window.parent !== window;
  function returnUrl() {
    try {
      const url = new URL(params.get('returnTo') || 'admin-courses.html', location.href);
      if (url.origin === location.origin && url.pathname === new URL('admin-courses.html', location.href).pathname)
        return url.pathname + url.search;
    } catch (_) { /* Внешние адреса возврата не используем. */ }
    return 'admin-courses.html';
  }
  const back = returnUrl();
  const editorUrl = (id, kind) => 'admin-fixtures.html?' + new URLSearchParams({ ...(id ? { id } : {}), ...(kind ? { new: kind } : {}), returnTo: back, ...(embedded ? { embedded: '1' } : {}) });
  const formatted = value => JSON.stringify(value, null, 2);
  const display = message => { status.textContent = message; };

  async function command(endpoint, body) {
    const fingerprint = endpoint + '\n' + JSON.stringify(body);
    if (!keys.has(fingerprint)) keys.set(fingerprint, crypto.randomUUID());
    try {
      const result = await Api.post(endpoint, body, { 'Idempotency-Key': keys.get(fingerprint) });
      keys.delete(fingerprint);
      return result;
    } catch (error) {
      if (error.status && error.status < 500 && ![408, 429].includes(error.status)) keys.delete(fingerprint);
      throw error;
    }
  }

  async function act(action) {
    if (busy) return;
    busy = true;
    display('Сохранение…');
    try { await action(); }
    catch (error) {
      status.setAttribute('role', 'alert');
      status.innerHTML = `<p>${esc(error.editorMessage || errorText(error))}</p>${fieldErrors(error.body?.error?.fieldErrors || error.body?.fieldErrors)}`;
    } finally { busy = false; }
  }

  async function list() {
    const entries = await Api.get(root + '?pageSize=100');
    host.innerHTML = `<section class="panel course-editor-section"><div class="course-actions">
      <a class="btn btn-primary" href="${esc(editorUrl(null, 'rest'))}">Новый набор для REST</a>
      <a class="btn btn-outline" href="${esc(editorUrl(null, 'sql'))}">Новый набор для SQL</a></div></section>
      <section class="panel course-editor-section">${entries.length ? `<ul class="course-editor-list">${entries.map(entry => `
        <li class="course-editor-card"><h3>${esc(entry.title)}</h3><p>${typeName(entry.kind)} · версия черновика ${esc(entry.version)}</p>
        <div class="course-actions"><a class="btn btn-outline btn-sm" href="${esc(editorUrl(entry.id))}">Открыть черновик</a>
        ${entry.latestRevisionId ? `<button type="button" class="btn btn-outline btn-sm" data-fixture-copy="${esc(entry.latestRevisionId)}">Копировать редакцию</button>` : ''}</div></li>`).join('')}</ul>`
        : '<p>Наборов пока нет. Создайте исходные данные для первого задания.</p>'}</section>`;
    for (const button of host.querySelectorAll('[data-fixture-copy]')) button.addEventListener('click', () => act(async () => {
      const saved = await command(root, { copy: true, sourceRevisionId: button.dataset.fixtureCopy });
      location.href = editorUrl(saved.id);
    }));
  }

  function form(kind) {
    host.innerHTML = `<section class="panel course-editor-section"><a href="${esc(editorUrl())}">Все наборы данных</a>
      <h2>${typeName(kind)} · ${draft ? 'черновик набора' : 'новый набор данных'}</h2>
      <p data-fixture-version class="muted"></p>
      <form><label class="field">Название<input required name="title" maxlength="240" value="${esc(draft?.title || '')}"></label>
        <label class="field">Структурированные данные в JSON<textarea required spellcheck="false" rows="16" name="data">${esc(formatted(draft?.data || example[kind]))}</textarea></label>
        <div class="course-actions"><button class="btn btn-primary" type="submit">Сохранить черновик</button>
        ${draft ? '<button class="btn btn-outline" type="button" data-fixture-revise>Подготовить версию для задания</button>' : ''}</div>
      </form><p data-fixture-revision class="muted"></p></section>`;
    const editor = host.querySelector('form');
    editor.addEventListener('input', () => { dirty = true; display('Есть несохранённые правки.'); });
    editor.addEventListener('submit', event => {
      event.preventDefault();
      act(async () => {
        const input = new FormData(editor);
        let data;
        try { data = JSON.parse(input.get('data')); }
        catch (_) { throw { editorMessage: 'Исправьте синтаксис JSON.' }; }
        const title = input.get('title');
        if (!draft) {
          const saved = await command(root, { kind, title, data });
          dirty = false;
          location.href = editorUrl(saved.id);
          return;
        }
        draft = await Api.put(`${root}/${path(draft.id)}/draft`, { expectedVersion: draft.version, title, data });
        dirty = false;
        versionLabel();
        display('Черновик сохранён.');
      });
    });
    host.querySelector('[data-fixture-revise]')?.addEventListener('click', () => act(async () => {
      if (dirty) throw { editorMessage: 'Сначала сохраните черновик.' };
      const revision = await command(`${root}/${path(draft.id)}/revisions`, { expectedVersion: draft.version });
      lastRevision = revision.id;
      versionLabel();
      display('Версия готова. Вернитесь к заданию и выберите этот набор данных.');
    }));
    versionLabel();
  }

  function versionLabel() {
    host.querySelector('[data-fixture-version]').textContent = draft ? 'Версия черновика ' + draft.version : '';
    host.querySelector('[data-fixture-revision]').textContent = lastRevision ? 'Последняя редакция: ' + lastRevision : '';
  }

  window.addEventListener('beforeunload', event => { if (dirty) { event.preventDefault(); event.returnValue = ''; } });
  document.addEventListener('DOMContentLoaded', async () => {
    await Api.ready;
    AppUI.mountHeader('admin');
    AppUI.mountFooter();
    host = document.getElementById('fixtureEditor');
    status = document.getElementById('fixtureStatus');
    document.body.classList.toggle('fixture-embedded', embedded);
    const returnLink = document.querySelector('[data-fixture-return]');
    returnLink.href = back;
    returnLink.textContent = embedded || params.has('returnTo') ? 'Вернуться к заданию' : 'Вернуться к курсам';
    document.addEventListener('click', async event => {
      const anchor = event.target.closest('a[href]');
      if (!anchor || event.defaultPrevented || event.ctrlKey || event.metaKey || event.shiftKey || event.altKey) return;
      if (busy) { event.preventDefault(); display('Дождитесь завершения сохранения.'); return; }
      if (anchor === returnLink && embedded || dirty) {
        event.preventDefault();
        if (dirty && !await AppUI.confirm({ title: 'Оставить изменения?', text: 'Несохранённые данные будут потеряны.', confirmText: 'Вернуться без сохранения', cancelText: 'Продолжить редактирование' })) return;
        dirty = false;
        if (anchor === returnLink && embedded) parent.postMessage({ type: 'ag:practice-data-close' }, location.origin);
        else location.href = anchor.href;
      }
    });
    if (!['METHODIST', 'SUPERADMIN'].includes(Api.user?.role)) {
      host.textContent = 'Библиотека доступна методисту и суперадминистратору.';
      return;
    }
    try {
      const id = params.get('id');
      const kind = params.get('new');
      if (id) {
        draft = await Api.get(`${root}/${path(id)}/draft`);
        form(draft.kind);
      } else if (Object.hasOwn(example, kind)) form(kind);
      else await list();
    } catch (error) { host.replaceChildren(); display(errorText(error)); }
  });
})();
