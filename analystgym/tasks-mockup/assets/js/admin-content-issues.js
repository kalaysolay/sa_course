/* Очередь редактора и закрытие обращения по ожидаемой версии. */
(function () {
  const { esc, path, loginUrl, errorText } = CourseLessons;
  const endpoint = '/api/admin/content-issues';
  const pageSize = 25;
  const date = value => esc(new Date(value).toLocaleString('ru-RU'));
  let host, dialog, stopped = false, generation = 0, status = 'new', offset = 0;

  function itemHtml(issue) {
    const attachment = issue.attachedSolution?.length ? `<details><summary>Приложенные учеником ответы</summary><dl>${issue.attachedSolution.map(item =>
      `<dt>${esc(item.question)}</dt><dd>${esc(item.choices.join(', '))}</dd>`).join('')}</dl></details>` : '';
    return `<article class="course-editor-card" data-issue="${esc(issue.id)}"><p class="muted">${date(issue.createdAt)}</p><p class="task-note">${esc(issue.message)}</p>
      <details><summary>Контекст сообщения</summary><dl><dt>Релиз</dt><dd>${esc(issue.releaseId)}</dd><dt>Урок</dt><dd>${esc(issue.lessonId)}</dd><dt>Блок урока</dt><dd>${esc(issue.placementId)}</dd>
      ${issue.checkId ? `<dt>Проверка</dt><dd>${esc(issue.checkId)}</dd>` : ''}</dl></details>${attachment}
      ${issue.status === 'new' ? '<div class="course-actions mt-16"><button type="button" class="btn btn-outline btn-sm" data-resolve>Отметить разобранным</button></div>'
        : `<p class="mt-16"><strong>Решение</strong> · ${date(issue.resolvedAt)}</p><p class="task-note">${esc(issue.resolution)}</p>`}</article>`;
  }

  function resolve(issue) {
    const modal = AppUI.modal({ title: 'Разбор сообщения', html: `<form><label class="field">Что было сделано?<textarea name="resolution" maxlength="2000" required></textarea></label>
      <button type="submit" class="btn btn-primary btn-sm">Закрыть обращение</button><p role="status" data-resolve-status></p></form>` });
    dialog = modal;
    const form = modal.body.querySelector('form');
    const submit = form.querySelector('[type=submit]');
    const notice = form.querySelector('[data-resolve-status]');
    form.addEventListener('submit', async event => {
      event.preventDefault();
      if (submit.disabled || stopped) return;
      const resolution = form.elements.resolution.value.trim();
      if (!resolution) { notice.textContent = 'Укажите решение.'; return; }
      notice.textContent = 'Сохранение…';
      submit.disabled = true;
      try {
        await Api.put(`${endpoint}/${path(issue.id)}`, { expectedVersion: issue.version, status: 'resolved', resolution });
        if (!stopped) { modal.close(); await load(); }
      } catch (error) {
        notice.textContent = error.status === 409 ? 'Обращение уже изменилось. Скопируйте решение и обновите очередь.' : errorText(error);
      } finally { submit.disabled = false; }
    });
    form.elements.resolution.focus();
  }

  async function load() {
    const request = ++generation;
    host.innerHTML = `<nav class="course-views" aria-label="Статус обращения"><button class="btn ${status === 'new' ? 'btn-primary' : 'btn-ghost'} btn-sm" type="button" data-status="new" aria-pressed="${status === 'new'}">Новые</button>
      <button class="btn ${status === 'resolved' ? 'btn-primary' : 'btn-ghost'} btn-sm" type="button" data-status="resolved" aria-pressed="${status === 'resolved'}">Разобранные</button></nav><div class="learn-body" data-issue-list><p role="status">Загрузка сообщений…</p></div>`;
    const list = host.querySelector('[data-issue-list]');
    for (const tab of host.querySelectorAll('[data-status]')) tab.onclick = () => { status = tab.dataset.status; offset = 0; load(); };
    try {
      const items = await Api.get(`${endpoint}?status=${status}&offset=${offset}&pageSize=${pageSize}`);
      if (stopped || request !== generation) return;
      list.innerHTML = `${items.length ? items.map(itemHtml).join('') : '<p class="muted">Здесь пока нет сообщений.</p>'}
        <div class="course-actions mt-16">${offset ? '<button type="button" class="btn btn-outline btn-sm" data-back>Предыдущая страница</button>' : ''}
        ${items.length === pageSize ? '<button type="button" class="btn btn-outline btn-sm" data-forward>Следующая страница</button>' : ''}</div>`;
      for (const button of list.querySelectorAll('[data-resolve]')) button.onclick = () => resolve(items.find(item => item.id === button.closest('[data-issue]').dataset.issue));
      const back = list.querySelector('[data-back]'), forward = list.querySelector('[data-forward]');
      if (back) back.onclick = () => { offset -= pageSize; load(); };
      if (forward) forward.onclick = () => { offset += pageSize; load(); };
    } catch (error) {
      if (stopped || request !== generation) return;
      list.innerHTML = `<p role="alert">${esc(errorText(error))}</p><button type="button" class="btn btn-outline btn-sm">Повторить</button>`;
      list.querySelector('button').onclick = load;
    }
  }

  document.addEventListener('DOMContentLoaded', async () => {
    await Api.ready;
    AppUI.mountHeader('admin');
    AppUI.mountFooter();
    host = document.getElementById('issuesHost');
    if (!Api.user) { host.innerHTML = `<a class="btn btn-primary" href="${esc(loginUrl('admin-content-issues.html'))}">Войти в аккаунт редактора</a>`; return; }
    if (!['METHODIST', 'SUPERADMIN'].includes(Api.user.role)) { host.innerHTML = '<p role="alert">У аккаунта нет доступа к обращениям.</p>'; return; }
    window.addEventListener('ag:before-account-change', () => { stopped = true; dialog?.close(); host.replaceChildren(); });
    await load();
  });
})();
