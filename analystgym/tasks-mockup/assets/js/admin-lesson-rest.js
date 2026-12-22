/* Редактор курса закрепляет конкретные редакции задания и фикстуры applications@1. */
window.AdminLessonRest = (function () {
  const { esc, path } = CourseLessons;
  const { authModes, bodyModes, choices, defaultRequest, requestFields, readFields, bindFields } = CourseRest;
  const endpoint = '/api/admin/activities';
  const editableFields = { method: 'Метод', path: 'Путь', pathParameters: 'Параметры пути', query: 'Параметры запроса',
    headers: 'Заголовки', body: 'Тело запроса', auth: 'Учебная авторизация' };
  const rowSections = { query: 'Параметры запроса', headers: 'Заголовки' };
  const fixedRowsControls = (selected, attribute) => `<p class="muted">Запретить добавлять строки: ученик меняет только готовые значения, пустой раздел скрыт.</p>
    <div class="course-actions">${Object.entries(rowSections).map(([key, label]) => `<label><input type="checkbox" ${attribute}="${key}" ${(selected || []).includes(key) ? 'checked' : ''}> ${label}</label>`).join('')}</div>`;
  const withKey = (list, key, on) => [...(list || []).filter(name => name !== key), ...(on ? [key] : [])];
  const allFormats = bodyModes.map(([mode]) => mode);
  const bodyModesControls = (selected, attribute) => `<p class="muted">Форматы тела для ученика. Если отмечен один, список выбора скрыт; если только «Без тела», скрыт весь раздел.</p>
    <div class="course-actions">${bodyModes.map(([mode, label]) => `<label><input type="checkbox" ${attribute}="${mode}" ${(selected || allFormats).includes(mode) ? 'checked' : ''}> ${label}</label>`).join('')}</div>`;
  const drafts = new Map();
  let library = [], fixtures = [];
  const stringify = data => JSON.stringify(data, null, 2);
  const button = (label, action, style = 'btn-outline') => `<button type="button" class="btn ${style} btn-sm" data-action="rest" data-value="${action}">${label}</button>`;
  const explainRules = {
    response_status: 'Проверяет HTTP-статус ответа выбранного шага.',
    response_header: 'Проверяет наличие или значение заголовка ответа выбранного шага.',
    response_json: 'Проверяет наличие или значение поля JSON по указателю RFC 6901.',
    response_field_equal: 'Сравнивает два поля JSON из сохранённых ответов.',
    intentional_calls: 'Считает отдельные завершённые HTTP-операции по методу, пути и шагу.',
    same_idempotency_pair: 'Ищет два вызова с тем же учебным ключом и телом, вернувших одну заявку.',
    created_resources: 'Проверяет число заявок, добавленных после загрузки фикстуры.'
  };

  // Описание условия помогает автору понять, к чему он пишет фразу, без чтения JSON.
  function describeRule(rule) {
    const value = data => rule.operator === 'equals' ? `${data} = ${JSON.stringify(rule.value)}` : `${data} есть в ответе`;
    const field = side => `${side?.stepId}: ${side?.responsePointer}`;
    switch (rule.type) {
      case 'response_status': return `${rule.stepId}: код ответа ${rule.status}`;
      case 'response_header': return `${rule.stepId}: заголовок ${value(rule.name)}`;
      case 'response_json': return `${rule.stepId}: ${value(rule.responsePointer || 'весь JSON')}`;
      case 'response_field_equal': return `${field(rule.left)} совпадает с ${field(rule.right)}`;
      case 'intentional_calls': return `Запрос ${rule.method} ${rule.path}${rule.expectedStatus ? ` с ответом ${rule.expectedStatus}` : ''}, минимум: ${rule.minimum}`;
      case 'same_idempotency_pair': return 'Повтор с тем же ключом вернул ту же заявку';
      case 'created_resources': return `Создано новых заявок: ${rule.count}`;
      default: return String(rule.type);
    }
  }

  function readRules(source) {
    try {
      const rules = JSON.parse(source).rules;
      return Array.isArray(rules) && rules.every(rule => rule && typeof rule === 'object') ? rules : null;
    } catch (error) { return null; }
  }

  function messageFields(source) {
    const rules = readRules(source);
    if (!rules) return '<p class="muted">Исправьте JSON проверки, чтобы написать фразы.</p>';
    return rules.map((rule, index) => `<label class="field">${index + 1}. ${esc(describeRule(rule))}<input data-rest-message="${index}" maxlength="300" value="${esc(rule.message || '')}" placeholder="Например: в ответе должны быть только одобренные заявки"></label>`).join('');
  }

  function defaults() {
    return { kind: 'rest', title: '', instructions: '', template: { id: 'applications', version: 1 }, fixtureRevisionId: '',
      trainingAuth: 'none', starter: defaultRequest(), editable: ['query', 'headers', 'auth'],
      steps: [{ id: 'list', instruction: 'Получите список заявок.' }], hints: [],
      referenceActions: [{ stepId: 'list', requestSource: 'starter', authSource: 'none' }],
      checks: { kind: 'rest_state', rules: [{ type: 'response_status', stepId: 'list', status: 200, message: 'Сервер должен ответить кодом 200' }] } };
  }

  function stateOf(block) {
    if (!drafts.has(block.id)) setState(block, { authorConfig: defaults() }, !block.activityRevisionId);
    return drafts.get(block.id);
  }

  function setState(block, source, showForm = true) {
    const config = source.authorConfig;
    drafts.set(block.id, { ...source, showForm, unsaved: false, inputs: {
      referenceActions: stringify(config.referenceActions), checks: stringify(config.checks), hints: config.hints.join('\n')
    } });
  }

  async function loadLibrary() {
    const [activities, fixtureList] = await Promise.all([
      Api.get(`${endpoint}?kind=rest&pageSize=100`), Api.get('/api/admin/fixtures?kind=rest&pageSize=100')
    ]);
    library = activities.filter(item => item.kind === 'rest');
    fixtures = fixtureList.filter(item => item.kind === 'rest' && item.latestRevisionId);
  }

  function render(block, supported = true) {
    const draft = stateOf(block);
    const config = draft.authorConfig;
    const stored = draft.inputs;
    const published = library.filter(item => item.revisionId || item.latestRevisionId).map(item => [item.id, item.title]);
    const knownFixtures = fixtures.map(item => [item.latestRevisionId, item.title]);
    if (config.fixtureRevisionId && !knownFixtures.some(([id]) => id === config.fixtureRevisionId)) {
      knownFixtures.push([config.fixtureRevisionId, `Текущая редакция · ${config.fixtureRevisionId}`]);
    }
    const stepControls = config.steps.map((step, index) => `<fieldset class="course-editor-card" data-rest-admin-step="${index}"><legend>HTTP-блок ${index + 1}</legend>
      <label class="field">Заголовок блока<input data-rest-admin="stepTitle" value="${esc(step.title || '')}"></label>
      <label class="field">Идентификатор<input data-rest-admin="stepId" value="${esc(step.id)}" spellcheck="false"></label>
      <label class="field">Инструкция<textarea data-rest-admin="instruction">${esc(step.instruction)}</textarea></label>
      <label class="field">Авторизация запроса<select data-rest-admin="stepAuthorization">${choices([['','Ученик настраивает сам'],['none','Без авторизации'],['read','Токен на чтение'],['write','Токен на чтение и запись']], step.authorization || '')}</select></label>
      <details><summary>Подготовленный запрос и доступные поля</summary>
        ${requestFields(step.starter || config.starter, [], true)}
        <div class="course-actions">${Object.entries(editableFields).map(([key,label]) => `<label><input type="checkbox" data-rest-step-editable="${key}" ${(step.editable || config.editable).includes(key) ? 'checked' : ''}> ${label}</label>`).join('')}</div>
        ${fixedRowsControls(step.fixedRows || config.fixedRows, 'data-rest-step-fixed')}
        ${bodyModesControls(step.bodyModes || config.bodyModes, 'data-rest-step-format')}</details>
      ${config.steps.length > 1 ? button('Удалить шаг', 'remove-step', 'btn-ghost') : ''}</fieldset>`).join('');
    return `<div data-rest-admin>
      <p class="muted">Учебный API applications@1</p>
      ${block.activityRevisionId ? `<p>Закреплённая редакция <code>${esc(block.activityRevisionId)}</code></p>` : '<p>Сохраните и закрепите редакцию задания.</p>'}
      ${supported ? '' : '<p role="status">REST-проверки могут быть недоступны на этом стенде.</p>'}
      <label class="field"><span>Обязательный блок</span><input type="checkbox" name="required" ${block.required ? 'checked' : ''}></label>
      ${published.length ? `<label class="field">Задание из библиотеки<select data-rest-library>${choices(published)}</select></label>
      <div class="course-actions">${button('Привязать редакцию', 'pin-library')}${button('Копировать задание', 'copy-library')}${button('Править задание', 'edit-library')}</div>` : ''}
      ${draft.showForm ? `<section class="course-editor-section mt-16">
        <label class="field">Название задания<input value="${esc(config.title)}" data-rest-admin="title"></label>
        <label class="field">Условие<textarea data-rest-admin="instructions">${esc(config.instructions)}</textarea></label>
        <label class="field">Авторизация учебного API<select data-rest-admin="trainingAuth">${choices(Object.entries(authModes), config.trainingAuth)}</select></label>
        <label class="field">Данные для практики<select data-rest-admin="fixtureRevisionId">${choices([['', 'Выберите подготовленную версию'], ...knownFixtures], config.fixtureRevisionId)}</select></label>
        <p class="muted">Набор заявок, который получит ученик в начале задания.</p>
        <div class="course-actions">${button('Создать набор данных', 'data-library', 'btn-ghost')}
          ${button('Обновить библиотеку', 'refresh-library')}</div>
        <fieldset class="rest-request-section mt-16"><legend>Поля для редактирования учеником</legend><div class="course-actions">
          ${Object.entries(editableFields).map(([key, label]) => `<label><input type="checkbox" data-rest-editable="${key}" ${config.editable.includes(key) ? 'checked' : ''}> ${label}</label>`).join('')}
        </div>${fixedRowsControls(config.fixedRows, 'data-rest-fixed')}${bodyModesControls(config.bodyModes, 'data-rest-format')}</fieldset>
        <h4 class="mt-16">Стартовый запрос</h4>${requestFields(config.starter, [], true)}
        <h4 class="mt-16">HTTP-блоки ученика</h4>${stepControls}${config.steps.length < 10 ? `<div class="mt-16">${button('Добавить HTTP-блок', 'add-step')}</div>` : ''}
        <label class="field mt-16">Подсказки, по строке<textarea data-rest-admin="hints">${esc(stored.hints)}</textarea></label>
        <details class="course-editor-card"><summary>Подсказки при неверном ответе</summary>
          <p class="muted">Ученик видит фразу первого невыполненного условия, поэтому порядок условий важен. Пишите, что должно получиться, а не готовый ответ. Без фразы показывается общая подсказка.</p>
          <div data-rest-messages>${messageFields(stored.checks)}</div></details>
        <details class="course-editor-card"><summary>Закрытые эталон и критерии</summary>
          <label class="field mt-16">Эталонные действия · JSON<textarea data-rest-admin="referenceActions" rows="7" spellcheck="false">${esc(stored.referenceActions)}</textarea></label>
          <p>Действие с <code>requestSource: "starter"</code> повторяет стартовый запрос. Используйте <code>none</code>, <code>session.read</code> или <code>session.write</code> как источник учебной авторизации.</p>
          <label class="field">Декларативная проверка · JSON<textarea data-rest-admin="checks" rows="8" spellcheck="false">${esc(stored.checks)}</textarea></label>
          <ul>${Object.entries(explainRules).map(([rule, description]) => `<li><code>${rule}</code>. ${description}</li>`).join('')}</ul></details>
        <div class="course-actions mt-16">${button('Сохранить настройки', 'save-activity')}${button('Зафиксировать редакцию', 'revise', 'btn-primary')}</div>
      </section>` : button('Составить новое задание', 'new')}
    </div>`;
  }

  function input(block, target) {
    const draft = stateOf(block);
    const config = draft.authorConfig;
    const field = target.dataset.restAdmin;
    const editable = target.dataset.restEditable;
    if (target.dataset.restStepEditable) {
      const index = Number(target.closest('[data-rest-admin-step]').dataset.restAdminStep);
      const key = target.dataset.restStepEditable;
      config.steps[index].editable = (config.steps[index].editable || config.editable).filter(name => name !== key);
      if (target.checked) config.steps[index].editable.push(key);
    } else if (target.dataset.restStepFixed) {
      const step = config.steps[Number(target.closest('[data-rest-admin-step]').dataset.restAdminStep)];
      step.fixedRows = withKey(step.fixedRows || config.fixedRows, target.dataset.restStepFixed, target.checked);
    } else if (target.dataset.restFixed) {
      config.fixedRows = withKey(config.fixedRows, target.dataset.restFixed, target.checked);
    } else if (target.dataset.restStepFormat) {
      const step = config.steps[Number(target.closest('[data-rest-admin-step]').dataset.restAdminStep)];
      step.bodyModes = withKey(step.bodyModes || config.bodyModes || allFormats, target.dataset.restStepFormat, target.checked);
    } else if (target.dataset.restFormat) {
      config.bodyModes = withKey(config.bodyModes || allFormats, target.dataset.restFormat, target.checked);
    } else if (field === 'stepTitle' || field === 'stepAuthorization') {
      const index = Number(target.closest('[data-rest-admin-step]').dataset.restAdminStep);
      const name = field === 'stepTitle' ? 'title' : 'authorization';
      if (target.value) config.steps[index][name] = target.value; else delete config.steps[index][name];
    } else if (editable) {
      config.editable = config.editable.filter(name => name !== editable);
      if (target.checked) config.editable.push(editable);
    } else if (target.dataset.restMessage) {
      // Фразы хранятся в том же JSON проверки, поэтому оба поля показывают одно значение.
      const checks = JSON.parse(draft.inputs.checks);
      const rule = checks.rules[Number(target.dataset.restMessage)];
      if (target.value.trim()) rule.message = target.value.trim(); else delete rule.message;
      draft.inputs.checks = stringify(checks);
      target.closest('[data-rest-admin]').querySelector('[data-rest-admin="checks"]').value = draft.inputs.checks;
    } else if (Object.hasOwn(draft.inputs, field)) {
      draft.inputs[field] = target.value;
      if (field === 'checks') target.closest('div[data-rest-admin]').querySelector('[data-rest-messages]').innerHTML = messageFields(target.value);
    } else if (field === 'stepId' || field === 'instruction') {
      const index = Number(target.closest('[data-rest-admin-step]').dataset.restAdminStep);
      config.steps[index][field === 'stepId' ? 'id' : field] = target.value;
    } else if (field) config[field] = target.value;
    else return false;
    draft.unsaved = true;
    return true;
  }

  function bind(block, panel, changed) {
    const host = panel.querySelector('[data-rest-request]');
    if (!host) return;
    bindFields(host, () => {
      const draft = stateOf(block);
      draft.authorConfig.starter = readFields(host);
      draft.unsaved = true;
      changed();
    });
    panel.querySelectorAll('[data-rest-admin-step]').forEach(card => {
      const request = card.querySelector('[data-rest-request]');
      bindFields(request, () => {
        const draft = stateOf(block);
        draft.authorConfig.steps[Number(card.dataset.restAdminStep)].starter = readFields(request);
        draft.unsaved = true;
        changed();
      });
    });
  }

  async function save(draft, command) {
    const config = { ...draft.authorConfig, hints: draft.inputs.hints.split(/\r?\n/).map(line => line.trim()).filter(Boolean) };
    for (const [name, label] of [['referenceActions', 'эталонных действий'], ['checks', 'критериев']]) {
      try { config[name] = JSON.parse(draft.inputs[name]); }
      catch (error) { throw { editorMessage: `Исправьте JSON ${label}.` }; }
    }
    if (!config.fixtureRevisionId) throw { editorMessage: 'Выберите подготовленную версию данных для практики.' };
    if (!draft.id) {
      const created = await command(endpoint, { kind: 'rest', authorConfig: config });
      draft.id = created.id;
      draft.version = created.version;
    } else if (draft.unsaved) {
      const result = await Api.put(`${endpoint}/${path(draft.id)}/draft`, { expectedVersion: draft.version, authorConfig: config });
      draft.version = result.version;
    }
    draft.authorConfig = config;
    draft.unsaved = false;
  }

  async function edit(block, action, target, command) {
    const draft = stateOf(block);
    const selectedId = target.closest('[data-rest-admin]').querySelector('[data-rest-library]')?.value;
    const selected = library.find(item => item.id === selectedId);
    const sourceRevisionId = selected?.revisionId || selected?.latestRevisionId;
    switch (action) {
      case 'refresh-library': await loadLibrary(); return 'Библиотека обновлена.';
      case 'new': setState(block, { authorConfig: defaults() }); return 'Заполните настройки нового задания.';
      case 'add-step': {
        const steps = draft.authorConfig.steps;
        let suffix = steps.length + 1;
        while (steps.some(step => step.id === `step-${suffix}`)) suffix++;
        steps.push({ id: `step-${suffix}`, instruction: '' });
        break;
      }
      case 'remove-step':
        draft.authorConfig.steps.splice(Number(target.closest('[data-rest-admin-step]').dataset.restAdminStep), 1);
        break;
      case 'pin-library':
        if (!sourceRevisionId) throw { editorMessage: 'Выберите задание с сохранённой редакцией.' };
        block.activityRevisionId = sourceRevisionId;
        drafts.delete(block.id);
        return 'Редакция привязана. Сохраните документ.';
      case 'copy-library': {
        if (!sourceRevisionId) throw { editorMessage: 'Выберите задание с сохранённой редакцией.' };
        const created = await command(endpoint, { kind: 'rest', copy: true, sourceRevisionId });
        setState(block, await Api.get(`${endpoint}/${path(created.id)}/draft`));
        return 'Копия задания создана.';
      }
      case 'edit-library':
        setState(block, await Api.get(`${endpoint}/${path(selectedId)}/draft`));
        return 'Открыт черновик задания.';
      case 'save-activity':
        await save(draft, command);
        return 'Настройки задания сохранены.';
      case 'revise': {
        await save(draft, command);
        const revision = await command(`${endpoint}/${path(draft.id)}/revisions`, { expectedVersion: draft.version });
        block.activityRevisionId = revision.id;
        drafts.delete(block.id);
        return 'Редакция привязана. Сохраните документ.';
      }
      default: throw new Error('Неизвестная операция редактора REST');
    }
    draft.unsaved = true;
    return 'Изменения задания ещё не сохранены.';
  }

  const pending = blocks => blocks.some(block => drafts.get(block.id)?.unsaved);
  const backup = blocks => blocks.filter(block => drafts.get(block.id)?.unsaved).map(block => {
    const { id, version, authorConfig, inputs } = drafts.get(block.id);
    return { placementId: block.id, activityId: id, version, authorConfig, inputDraft: inputs };
  });
  const forget = id => drafts.delete(id);
  return { loadLibrary, render, input, edit, bind, pending, backup, forget };
})();
