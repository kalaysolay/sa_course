/* Каталог и чтение неизменяемых курсов из API приложения. */
(function () {
  const { esc, path, url, loginUrl, errorText, renderDocument, tabs, views } = CourseLessons;
  const page = new URLSearchParams(location.search);
  const id = page.get('id');
  const lessonId = page.get('lesson');
  const runId = page.get('run');
  const view = Object.hasOwn(views, page.get('view')) ? page.get('view') : 'lecture';
  const commands = new Map();
  let stopped = false, run = null, quizViews = [], restViews = [], navigating = false, newerRelease = false;
  const active = () => !stopped;
  const lessonLink = (course, lesson, section) => url(course, lesson, section, run?.id);
  const runPath = () => '/api/learning/runs/' + path(run.id);

  function showError(host, error, retry) {
    if (stopped) return;
    host.innerHTML = `<div class="empty-state" role="alert"><h2>${esc(errorText(error))}</h2>
      <button type="button" class="btn btn-outline btn-sm" data-retry>Повторить</button></div>`;
    host.querySelector('[data-retry]').onclick = retry;
  }

  async function catalog(host) {
    host.innerHTML = '<p role="status">Загрузка курсов…</p>';
    try {
      const response = await Api.get('/api/courses');
      if (stopped) return;
      const courses = Array.isArray(response) ? response : response.items;
      host.innerHTML = courses.length ? courses.map(course => {
        const description = esc(course.description);
        const outcomes = (course.outcomes || []).slice(0, 3).map(item => `<li>${esc(item)}</li>`).join('');
        return `<article class="panel card-hover course-card">
          <div class="course-card-top"><div class="grow"><h2>${esc(course.title)}</h2><p class="desc">${description}</p></div></div>
          ${outcomes ? `<ul class="course-outcomes">${outcomes}</ul>` : ''}
          <div class="course-foot"><span class="course-price-free">Бесплатно</span><a class="btn btn-outline btn-sm" href="${esc(url(course.id))}">К программе</a></div></article>`;
      }).join('') : `<div class="empty-state" style="grid-column:1/-1"><h2>Курсы готовятся</h2>
          <p class="muted" style="margin-bottom:16px">Пока можно потренироваться на задачах: решение разберёт ИИ по критериям собеседования.</p>
          <a class="btn btn-primary" href="catalog.html">Перейти к задачам</a></div>`;
      // Вход предлагаем, только когда за ним действительно есть уроки.
      if (courses.length && !Api.user) {
        document.getElementById('coursesLead').textContent = 'Программы курсов и пробные уроки. Войдите, чтобы бесплатно открыть остальные уроки.';
      }
    } catch (error) { showError(host, error, () => catalog(host)); }
  }

  function sidebar(course, current) {
    let number = 0;
    return `<aside class="learn-side"><nav class="panel learn-lessons" aria-label="Уроки курса">
      ${course.modules.map(module => `<section><h3 class="course-module-title">${esc(module.title)}</h3>${module.lessons.map(lesson => {
        const locked = !Api.user && !lesson.preview;
        const active = current === lesson.id;
        const done = run?.lessons.find(item => item.lessonId === lesson.id)?.completed;
        return `<a class="lesson-link" href="${esc(lessonLink(course.id, lesson.id))}" data-current="${active}" data-locked="${locked}" data-done="${Boolean(done)}"${active ? ' aria-current="page"' : ''}>
          <span class="lesson-num" aria-hidden="true">${++number}</span><span><span class="lt">${esc(lesson.title)}</span>
          <span class="lm">${esc(lesson.durationMinutes)} мин${locked ? ' · нужен вход' : ''}${done ? ' · завершён' : ''}</span></span></a>`;
      }).join('')}</section>`).join('')}</nav></aside>`;
  }

  function overview(course) {
    const lessons = course.modules.flatMap(module => module.lessons);
    const first = Api.user ? lessons.find(lesson => lesson.id === run?.resumeLessonId) || lessons[0] : lessons.find(lesson => lesson.preview);
    return `<header class="page-head"><h1>${esc(course.title)}</h1><p class="lead">${esc(course.description)}</p></header>
      <div class="learn-layout">${sidebar(course)}<main class="learn-main panel learn-body">
        <h2>О курсе</h2>${course.audience ? `<p>${esc(course.audience)}</p>` : ''}
        ${course.outcomes?.length ? `<h3>Результаты обучения</h3><ul>${course.outcomes.map(item => `<li>${esc(item)}</li>`).join('')}</ul>` : ''}
        ${run ? `<p data-course-progress>${courseProgress()}</p>` : ''}
        <div class="course-actions">${first ? `<a class="btn ${run || !Api.user ? 'btn-primary' : 'btn-outline'}" href="${esc(lessonLink(course.id, first.id))}">${run ? 'Открыть урок' : Api.user ? 'Читать урок' : 'Открыть пробный урок'}</a>` : ''}
        ${!Api.user ? `<a class="btn btn-outline" href="${esc(loginUrl(url(course.id, lessons[0]?.id)))}">Войти для доступа к курсу</a>` : ''}
        ${Api.user && !run ? '<button type="button" class="btn btn-primary" data-enroll="overview">Начать или продолжить прохождение</button>' : ''}
        ${run?.active ? '<button type="button" class="btn btn-outline" data-repeat>Начать новое прохождение</button>' : ''}</div><p role="status" data-course-action-status></p>
      </main></div>`;
  }

  function courseProgress() {
    return `${run.lessons.filter(item => item.completed).length} из ${run.lessons.length} уроков завершено`;
  }

  async function command(endpoint, payload) {
    const identity = endpoint + '\n' + JSON.stringify(payload);
    if (!commands.has(identity)) commands.set(identity, crypto.randomUUID());
    try {
      const result = await Api.post(endpoint, payload, { 'Idempotency-Key': commands.get(identity) });
      commands.delete(identity);
      return result;
    } catch (error) {
      if (error.status && error.status < 500 && ![408, 429].includes(error.status)) commands.delete(identity);
      throw error;
    }
  }

  function bindRunActions(host, course) {
    for (const trigger of host.querySelectorAll('[data-enroll],[data-repeat]')) trigger.onclick = async () => {
      const repeat = trigger.hasAttribute('data-repeat');
      const actionStatus = host.querySelector('[data-course-action-status]');
      if (repeat && !await AppUI.confirm({ title: 'Начать новый проход?', text: 'Сохранятся история и результаты прежнего прохождения. Новый проход начнётся с текущего релиза.' })) return;
      trigger.disabled = true;
      actionStatus.textContent = 'Загрузка прохождения…';
      try {
        const context = repeat ? await command(runPath() + '/repeat', { expectedRunVersion: run.version })
          : await command(`/api/courses/${path(course.id)}/enrollments`, {});
        if (!active()) return;
        const next = await Api.get(`/api/learning/runs/${path(context.id)}`);
        if (!active()) return;
        const pinned = next.overview.modules.flatMap(module => module.lessons);
        const requested = trigger.dataset.enroll === 'lesson' && pinned.find(item => item.id === lessonId);
        const destination = url(course.id, requested ? requested.id : next.resumeLessonId || pinned[0]?.id, requested ? view : 'lecture', next.id);
        location.href = destination + (requested ? location.hash : '');
      } catch (error) {
        if (active()) actionStatus.textContent = errorText(error);
        trigger.disabled = false;
      }
    };
  }

  async function lesson(host, course, info) {
    const all = course.modules.flatMap(module => module.lessons);
    const position = all.indexOf(info);
    const navLink = (item, label) => item ? `<a class="btn btn-outline btn-sm" href="${esc(lessonLink(course.id, item.id))}">${label}</a>` : '';
    const link = tab => lessonLink(course.id, info.id, tab);
    const progress = run ? `<section class="course-progress"><p aria-live="polite" data-lesson-progress></p>
      ${run.active ? '<button type="button" class="btn btn-outline btn-sm" data-read-toggle>Прочитано</button>' : ''}</section>` : '';
    host.innerHTML = `<div class="learn-layout">${sidebar(course, info.id)}<main class="learn-main panel">
      <header class="course-lesson-head">
        <div><p class="muted">${esc(course.title)} · ${esc(info.durationMinutes)} мин</p><h1>${esc(info.title)}</h1>
        ${info.objective ? `<p class="lead">${esc(info.objective)}</p>` : ''}</div>
        <nav class="course-actions" aria-label="Переход между уроками">${navLink(all[position - 1], '← Предыдущий')}${navLink(all[position + 1], 'Следующий →')}</nav>
      </header>${newerRelease ? '<div class="course-progress"><p>Доступна обновлённая версия курса. Результаты этого прохождения сохранятся в истории.</p><button type="button" class="btn btn-primary btn-sm" data-repeat>Открыть обновлённый курс</button></div>' : ''}${tabs(view, link)}<div class="learn-body" data-document><p role="status">Загрузка урока…</p></div>${progress}
      <div class="course-progress" data-actions>${Api.user && !run ? '<button type="button" class="btn btn-outline btn-sm" data-enroll="lesson">Начать или продолжить прохождение</button>' : ''}<p role="status" data-course-action-status></p></div></main></div>`;
    const documentHost = host.querySelector('[data-document]');
    if (!Api.user && !info.preview) {
      documentHost.innerHTML = `<h2>Войдите, чтобы открыть урок</h2><p>Доступ к курсу бесплатный.</p><a class="btn btn-primary" href="${esc(loginUrl(link(view)))}">Войти</a>`;
      return;
    }
    try {
      const endpoint = run ? `${runPath()}/lessons/${path(info.id)}` : `/api/courses/${path(course.id)}/${Api.user ? 'lessons' : 'preview-lessons'}/${path(info.id)}`;
      let response = await Api.get(endpoint);
      if (!active()) return;
      const stateFor = blockId => response.placements?.find(item => item.placementId === blockId);
      renderDocument(documentHost, response.document, view, link, block => {
        const back = link(view) + '#placement-' + path(block.id);
        const state = stateFor(block.id);
        return CourseQuizzes.widget(block, state, back, run) ?? CourseRest.widget(block, state, back, { run, readOnly: run?.active === false });
      });
      for (const anchor of documentHost.querySelectorAll('[data-course-lesson-link]')) {
        const target = new URL(anchor.href);
        if (run && target.searchParams.get('id') === course.id) {
          target.searchParams.set('run', run.id);
          anchor.href = target.href;
        }
      }
      bindRunActions(host, course);
      if (!run) return;
      const showProgress = () => {
        const outstanding = response.document.blocks.filter(block => block.required && !stateFor(block.id)?.passed && !stateFor(block.id)?.waived).length;
        host.querySelector('[data-lesson-progress]').textContent = response.completed ? 'Урок завершён.'
          : [response.readAcknowledged ? '' : 'Подтвердите чтение.', outstanding ? `Обязательных блоков осталось: ${outstanding}.` : ''].filter(Boolean).join(' ');
        const read = host.querySelector('[data-read-toggle]');
        if (read) read.textContent = response.readAcknowledged ? 'Снять отметку о прочтении' : 'Отметить прочитанным';
      };

      function applyStatus(status) {
        response = { ...response, ...status };
        const live = run.lessons.find(item => item.lessonId === info.id);
        if (live) Object.assign(live, { completed: response.completed, readAcknowledged: response.readAcknowledged });
        const aside = host.querySelector('.learn-side');
        if (aside) aside.outerHTML = sidebar(course, info.id);
        showProgress();
        [...quizViews, ...restViews].forEach(({ id, widget }) => widget.update(stateFor(id)));
      }

      const checks = new Map();
      async function afterCheck(blockId, passed, check) {
        if (check?.id && response.document.blocks.some(block => block.id === blockId && block.type === 'quiz')) checks.set(blockId, check.id);
        try {
          for (let attempt = 0; attempt < 6 && active(); attempt++) {
            const latest = await Api.get(endpoint);
            if (!active()) return;
            applyStatus(latest);
            if (!passed || stateFor(blockId)?.passed) return;
            await new Promise(resolve => setTimeout(resolve, 350));
          }
          if (active()) host.querySelector('[data-course-action-status]').textContent = 'Результат получен. Сервер обновляет прогресс.';
        } catch (error) {
          if (active()) host.querySelector('[data-course-action-status]').textContent = 'Результат получен. Обновите страницу, чтобы увидеть прогресс.';
        }
      }

      quizViews = [...documentHost.querySelectorAll('[data-quiz]')].map(article => {
        const id = article.dataset.quiz;
        const block = response.document.blocks.find(item => item.id === id);
        return { id, widget: CourseQuizzes.bind(article, block, run, afterCheck, active) };
      });
      restViews = [...documentHost.querySelectorAll('[data-rest]')].map(article => {
        const id = article.dataset.rest;
        const block = response.document.blocks.find(item => item.id === id);
        return { id, widget: CourseRest.bind(article, block, { run }, afterCheck, active) };
      });
      CourseContentIssues.attach(documentHost, response.document, run, () => quizViews, checks, active);
      showProgress();
      const read = host.querySelector('[data-read-toggle]');
      if (read) read.onclick = async () => {
        read.disabled = true;
        const status = host.querySelector('[data-course-action-status]');
        status.textContent = 'Сохранение отметки…';
        try {
          const result = await Api.put(endpoint + '/read', { readAcknowledged: !response.readAcknowledged });
          if (active()) { applyStatus(result); status.textContent = ''; }
        } catch (error) { if (active()) status.textContent = errorText(error); }
        finally { read.disabled = false; }
      };
    } catch (error) { showError(documentHost, error, () => lesson(host, course, info)); }
  }

  async function openCourse(host) {
    host.innerHTML = '<p role="status">Загрузка программы…</p>';
    const crumbs = document.getElementById('crumbs');
    crumbs.innerHTML = '<a href="courses.html">Курсы</a>';
    if (!id && !runId) { host.innerHTML = '<p class="muted">Выберите курс в каталоге.</p>'; return; }
    if (runId && !Api.user) {
      host.innerHTML = `<div class="empty-state"><h2>Войдите, чтобы продолжить своё прохождение</h2><a class="btn btn-primary" href="${esc(loginUrl(url(id, lessonId, view, runId) + location.hash))}">Войти</a></div>`;
      return;
    }
    try {
      run = runId ? await Api.get('/api/learning/runs/' + path(runId)) : null;
      const course = run?.overview || await Api.get('/api/courses/' + path(id));
      if (run?.active) {
        try { newerRelease = (await Api.get('/api/courses/' + path(course.id))).releaseId !== course.releaseId; }
        catch (error) { /* Текущее прохождение доступно независимо от новой витрины. */ }
      }
      if (!active()) return;
      document.title = `${course.title} — AnalystGym`;
      crumbs.innerHTML += `<span class="sep">/</span><a href="${esc(lessonLink(course.id))}">${esc(course.title)}</a>`;
      if (!lessonId) { host.innerHTML = overview(course); bindRunActions(host, course); return; }
      const info = course.modules.flatMap(module => module.lessons).find(item => item.id === lessonId);
      if (!info) { host.innerHTML = '<p role="status">Урок не найден. Выберите урок в программе курса.</p>' + sidebar(course); return; }
      await lesson(host, course, info);
    } catch (error) { showError(host, error, () => openCourse(host)); }
  }

  document.addEventListener('DOMContentLoaded', async () => {
    await Api.ready;
    if (CourseLessons.demoMode()) return;
    AppUI.mountHeader('courses', 'course');
    AppUI.mountFooter('course');
    const catalogHost = document.getElementById('coursesHost');
    const host = catalogHost || document.getElementById('courseHost');
    window.addEventListener('ag:before-account-change', () => { stopped = true; host.replaceChildren(); });
    window.addEventListener('beforeunload', event => { if (!navigating && [...quizViews, ...restViews].some(({ widget }) => widget.dirty())) { event.preventDefault(); event.returnValue = ''; } });
    document.addEventListener('click', async event => {
      const anchor = event.target.closest('a[href]');
      if (!anchor || anchor.target === '_blank' || event.defaultPrevented || event.ctrlKey || event.metaKey || event.shiftKey || event.altKey) return;
      const unsaved = [...quizViews, ...restViews].filter(({ widget }) => widget.dirty());
      if (!unsaved.length) return;
      event.preventDefault();
      const saved = await Promise.all(unsaved.map(({ widget }) => widget.flush()));
      if (!active()) return;
      if (saved.every(Boolean) || await AppUI.confirm({ title: 'Продолжить переход?', text: 'Черновик на сервере не сохранён. Скопируйте решение перед уходом, если нужно.' })) {
        navigating = true;
        location.href = anchor.href;
      }
    });
    if (catalogHost) await catalog(host);
    else await openCourse(host);
  });
})();
