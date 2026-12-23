/* Учебный тест в pinned-прохождении: черновик, проверка и история принадлежат аккаунту. */
window.CourseQuizzes = (function () {
  const { esc, path, loginUrl, errorText } = CourseLessons;
  const percent = value => Number(value).toLocaleString('ru-RU', { maximumFractionDigits: 2 });

  function widget(block, state, next, run, preview) {
    const quiz = block.quiz;
    if (block.type !== 'quiz' || !quiz) return undefined;
    const done = state?.passed && !state.waived ? ' is-done' : '';
    const header = `${CourseLessons.activityHead('quiz', progress(block, state), 'data-quiz-progress')}<h2>${esc(quiz.title)}</h2>
      ${quiz.instructions ? AppMD.renderRestricted(quiz.instructions) : ''}`;
    if (preview === 'read') return `<article class="course-quiz activity-card${done}">${header}</article>`;
    if ((!run && preview !== 'edit') || (run && (!Api.user || state?.waived || !run.active))) {
      const help = !Api.user ? `<a class="btn btn-primary btn-sm" href="${esc(loginUrl(next))}">Войти для проверки ответов</a>`
        : !run ? '<button type="button" class="btn btn-primary btn-sm" data-enroll="lesson">Начать или продолжить прохождение</button>' : '';
      return `<article class="course-quiz activity-card${done}">${header}${help}</article>`;
    }
    return `<article class="course-quiz activity-card${done}" data-quiz="${esc(block.id)}">${header}<p>Проходной порог ${esc(quiz.passingPercent)}%</p>
      <form data-quiz-form><fieldset data-quiz-answers disabled><legend class="sr-only">Ответы</legend>${quiz.questions.map((item, index) => `<fieldset class="course-quiz-question" data-question="${esc(item.id)}">
        <legend>${index + 1}. ${esc(item.prompt)}</legend><p class="muted">${item.type === 'single' ? 'Выберите один вариант' : 'Выберите все подходящие варианты'}</p>
        ${item.options.map(answer => `<label><input type="${item.type === 'single' ? 'radio' : 'checkbox'}" name="${esc(block.id + '-' + item.id)}" value="${esc(answer.id)}"> ${esc(answer.text)}</label>`).join('')}
      </fieldset>`).join('')}</fieldset>
      <div class="course-actions"><button class="btn btn-primary btn-sm" type="submit" disabled>Проверить ответы</button>
      ${preview ? '' : '<button type="button" class="btn btn-ghost btn-sm" data-quiz-history>История проверок</button>'}</div></form>
      <div data-quiz-sync aria-live="polite">${preview ? '' : '<p>Загрузка черновика…</p>'}</div><div data-quiz-result aria-live="polite"></div></article>`;
  }

  function progress(block, state) {
    if (state?.waived) return 'Исключён автором из обязательных';
    return `${block.required ? 'Обязательный' : 'Необязательный'} · ${state?.passed ? 'Зачтён' : state?.status === 'in_progress' ? 'Начат' : 'Ожидает проверки'}`;
  }

  function feedback(check, block) {
    const result = check.result;
    if (!result) return '<p>Срок хранения подробностей проверки истёк. Зачёт сохранён в истории.</p>';
    const rows = result.feedback.map(item => {
      const question = block.quiz.questions.find(candidate => candidate.id === item.questionId);
      const correct = question?.options.filter(answer => item.correctOptionIds.includes(answer.id)).map(answer => answer.text) || [];
      return `<li><strong>${esc(question?.prompt)}</strong><p><strong class="${item.correct ? 'quiz-right' : 'quiz-wrong'}">${item.correct ? 'Верно' : 'Неверно'}.</strong> Правильный ответ: ${esc(correct.join(', '))}.</p>
        ${item.explanation ? AppMD.renderRestricted(item.explanation) : ''}</li>`;
    });
    return `<p><strong>${result.outcome === 'passed' ? 'Тест зачтён' : 'Порог не достигнут'}</strong> · ${esc(result.correctQuestions)} из ${esc(result.totalQuestions)} · ${percent(result.percent)}% · нужно ${esc(result.passingPercent)}%</p>
      <ol>${rows.join('')}</ol>${check.detailsAvailableUntil
        ? `<p class="muted">Подробности доступны до ${esc(new Date(check.detailsAvailableUntil).toLocaleDateString('ru-RU'))}.</p>` : ''}`;
  }

  function bind(article, block, run, onChecked, active) {
    const owner = String(Api.user.id);
    const root = `/api/learning/runs/${path(run.id)}/blocks/${path(block.id)}`;
    const key = `analystgym:learning-draft:v1:${owner}:${run.id}:${block.id}`;
    const answers = article.querySelector('[data-quiz-answers]');
    const sync = article.querySelector('[data-quiz-sync]');
    const output = article.querySelector('[data-quiz-result]');
    const submit = article.querySelector('[type=submit]');
    const form = article.querySelector('form');
    let dirty = false, initialized = false, checking = false, conflicted = false;
    let version = 0, edits = 0, timer, saving, sentCheck;
    const belongs = () => active() && String(Api.user?.id) === owner;
    const getPayload = () => ({ answers: [...answers.querySelectorAll('[data-question]')].map(question => ({
      questionId: question.dataset.question, optionIds: [...question.querySelectorAll('input:checked')].map(answer => answer.value)
    })).filter(item => item.optionIds.length) });

    function apply(payload) {
      for (const node of answers.querySelectorAll('[data-question]')) {
        const ids = payload?.answers?.find(item => item.questionId === node.dataset.question)?.optionIds || [];
        for (const answer of node.querySelectorAll('input')) answer.checked = ids.includes(answer.value);
      }
    }

    function readBackup() {
      try { return JSON.parse(localStorage.getItem(key)); }
      catch (error) { return null; }
    }

    function backup(payload) {
      try { localStorage.setItem(key, JSON.stringify({ version, payload })); }
      catch (error) { /* Ответы остаются в форме. */ }
    }

    function clearBackup(payload) {
      if (JSON.stringify(readBackup()?.payload) !== JSON.stringify(payload)) return;
      try { localStorage.removeItem(key); }
      catch (error) { /* Очистка не влияет на подтверждение сервера. */ }
    }

    function updateControls() {
      answers.disabled = !initialized || checking;
      submit.disabled = !initialized || checking || conflicted || getPayload().answers.length !== block.quiz.questions.length;
    }

    function showSync(text, buttons = '') {
      if (belongs()) sync.innerHTML = `<p>${esc(text)}</p>${buttons}`;
    }

    function commit() {
      clearTimeout(timer);
      if (!belongs() || !initialized || conflicted) return Promise.resolve(false);
      if (saving) return saving.then(saved => saved && commit());
      if (!dirty) return Promise.resolve(true);
      const payload = getPayload(), observed = edits;
      showSync('Сохранение черновика…');
      saving = Api.put(root + '/draft', { expectedVersion: version, payload }).then(saved => {
        if (!belongs()) return false;
        version = saved.version;
        if (observed === edits) {
          dirty = false;
          clearBackup(payload);
          showSync('Черновик сохранён.');
        } else backup(getPayload());
        return true;
      }).catch(error => {
        if (!belongs()) return false;
        conflicted = error.status === 409;
        updateControls();
        showSync(conflicted ? 'Черновик на другом устройстве изменился. Ваши ответы остались в форме.' : 'Черновик не сохранён на сервере.',
          `<div class="course-actions"><button type="button" class="btn btn-outline btn-sm" data-draft-retry>${conflicted ? 'Загрузить серверный черновик' : 'Повторить сохранение'}</button>
          <button type="button" class="btn btn-ghost btn-sm" data-draft-copy>Скопировать ответы</button></div>`);
        return false;
      }).finally(() => { saving = null; });
      return saving;
    }

    async function load(useBackup) {
      try {
        const saved = await Api.get(root + '/draft');
        if (!belongs()) return;
        const local = readBackup();
        version = saved.version;
        initialized = true;
        if (useBackup && local && JSON.stringify(local.payload) !== JSON.stringify(saved.payload)) {
          apply(local.payload);
          dirty = true;
          conflicted = local.version !== version;
          if (conflicted) showSync('Есть несохранённая локальная копия. На сервере уже другая версия.',
            '<div class="course-actions"><button type="button" class="btn btn-outline btn-sm" data-draft-retry>Загрузить серверный черновик</button><button type="button" class="btn btn-ghost btn-sm" data-draft-copy>Скопировать ответы</button></div>');
          else await commit();
        } else {
          if (local) clearBackup(local.payload);
          apply(saved.payload);
          conflicted = false;
          dirty = false;
          showSync(saved.version ? 'Черновик восстановлен.' : '');
        }
        updateControls();
      } catch (error) {
        showSync(errorText(error), '<button type="button" class="btn btn-outline btn-sm" data-draft-retry>Повторить загрузку</button>');
      }
    }

    form.addEventListener('input', () => {
      if (!belongs()) return;
      edits++;
      dirty = true;
      backup(getPayload());
      updateControls();
      clearTimeout(timer);
      if (!conflicted) { showSync('Черновик ещё не сохранён.'); timer = setTimeout(commit, 550); }
    });

    sync.addEventListener('click', async event => {
      if (event.target.hasAttribute('data-draft-copy')) {
        const modal = AppUI.modal({ title: 'Черновик ответов', html: `<label class="field">Ответы<textarea readonly>${esc(JSON.stringify(getPayload(), null, 2))}</textarea></label>` });
        modal.body.querySelector('textarea').select();
      }
      if (!event.target.hasAttribute('data-draft-retry')) return;
      if (conflicted) {
        if (await AppUI.confirm({ title: 'Восстановить серверную версию?', text: 'Текущие ответы в этой форме заменятся сохранёнными.' })) await load(false);
      } else if (!initialized) await load(true);
      else await commit();
    });

    form.addEventListener('submit', async event => {
      event.preventDefault();
      if (!belongs() || submit.disabled) return;
      const payload = getPayload();
      if (sentCheck && JSON.stringify(sentCheck.payload) !== JSON.stringify(payload)) {
        output.textContent = 'Восстановите прежние ответы и повторите проверку с прежним ключом.';
        const recover = document.createElement('button');
        recover.type = 'button'; recover.className = 'btn btn-outline btn-sm'; recover.textContent = 'Восстановить предыдущую отправку';
        recover.onclick = () => { apply(sentCheck.payload); edits++; dirty = true; backup(getPayload()); updateControls(); form.requestSubmit(); };
        output.append(' ', recover);
        return;
      }
      checking = true;
      updateControls();
      try {
        while (dirty && belongs()) if (!await commit()) return;
        if (!belongs()) return;
        sentCheck ||= { payload, key: crypto.randomUUID() };
        output.textContent = 'Проверка ответов…';
        const check = await Api.post(root + '/checks', sentCheck.payload, { 'Idempotency-Key': sentCheck.key });
        if (!belongs()) return;
        output.innerHTML = feedback(check, block);
        sentCheck = null;
        await onChecked(block.id, check.outcome === 'passed', check);
      } catch (error) {
        if (error.status && error.status < 500 && ![408, 429].includes(error.status)) sentCheck = null;
        if (belongs()) output.textContent = errorText(error);
      } finally { checking = false; updateControls(); }
    });

    article.querySelector('[data-quiz-history]').addEventListener('click', async () => {
      if (!belongs()) return;
      try {
        const response = await Api.get(root + '/checks');
        if (!belongs()) return;
        const items = Array.isArray(response) ? response : response.items;
        const html = items.length ? items.map(item => `<details class="course-editor-card"><summary>${esc(new Date(item.createdAt).toLocaleString('ru-RU'))} · ${item.outcome === 'passed' ? 'Зачтён' : 'Порог не достигнут'}</summary>${feedback(item, block)}</details>`).join('') : '<p>Проверок пока нет.</p>';
        AppUI.modal({ title: 'История проверок', html, wide: true });
      } catch (error) { if (belongs()) output.textContent = errorText(error); }
    });

    load(true);
    return {
      dirty: () => dirty,
      flush: async () => { while (dirty && belongs()) if (!await commit()) return false; return true; },
      update: state => {
        article.querySelector('[data-quiz-progress]').textContent = progress(block, state);
        article.classList.toggle('is-done', Boolean(state?.passed && !state.waived));
        if (state?.waived) form.hidden = true;
      }
    };
  }

  function bindPreview(article, block, send) {
    const form = article.querySelector('form');
    const fields = form.querySelector('[data-quiz-answers]');
    const submit = form.querySelector('[type=submit]');
    const output = article.querySelector('[data-quiz-result]');
    const collect = () => [...fields.querySelectorAll('[data-question]')].map(question => ({
      questionId: question.dataset.question, optionIds: [...question.querySelectorAll('input:checked')].map(input => input.value)
    }));
    let busy = false;
    const update = () => { submit.disabled = busy || collect().some(answer => !answer.optionIds.length); };
    fields.disabled = false;
    form.addEventListener('change', update);
    form.addEventListener('submit', async event => {
      event.preventDefault();
      if (submit.disabled) return;
      busy = true;
      update();
      try {
        const check = await send({ answers: collect() });
        output.innerHTML = feedback(check, block);
      } catch (error) {
        output.textContent = errorText(error);
      } finally {
        busy = false;
        update();
      }
    });
  }

  return { widget, bind, bindPreview };
})();
