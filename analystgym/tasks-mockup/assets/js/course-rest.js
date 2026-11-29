/* Конструктор вызова учебного API applications@1 и управление своей средой. */
window.CourseRest = (function () {
  const { esc, path, loginUrl, errorText } = CourseLessons;
  const methods = ['GET', 'POST', 'PUT', 'PATCH', 'DELETE'];
  const authModes = { none: 'Без авторизации', bearer: 'Bearer', basic: 'Basic', api_key: 'API key' };
  const inflight = new Set(['creating', 'resetting', 'stopping', 'queued', 'running', 'pending']);
  const sessionText = { creating: 'Подготовка среды', ready: 'Среда готова', resetting: 'Среда сбрасывается',
    stopping: 'Сервер останавливает работу', needs_recovery: 'Исход операции неизвестен. Требуется сброс среды.',
    expired: 'Время работы среды истекло', failed: 'Подготовить среду не удалось', closed: 'Среда закрыта' };
  const opText = { queued: 'Запрос в очереди', running: 'Запрос выполняется', succeeded: 'Получен ответ API',
    rejected: 'Сервер отклонил запрос', failed: 'Техническая ошибка', timed_out: 'Превышено время операции',
    cancelled: 'Операция отменена', outcome_unknown: 'Изменение могло сохраниться. Исход операции неизвестен.' };
  const sensitiveHeader = /^(?:authorization|proxy-authorization|cookie|set-cookie|x-api-key)$/i;
  const defaultRequest = () => ({ method: 'GET', pathTemplate: '/applications', pathParameters: [], query: [], headers: [], body: { mode: 'none' } });
  const bodyModes = [['none', 'Без тела'], ['raw', 'Исходный текст'], ['binary', 'Двоичный файл'], ['multipart', 'Multipart-вложение']];
  const text = value => value == null ? '' : String(value);

  function choices(values, current) {
    return values.map(([value, label]) => `<option value="${esc(value)}"${value === current ? ' selected' : ''}>${esc(label)}</option>`).join('');
  }

  function pairs(rows) {
    return (rows || []).map(row => ({ name: text(row.name), value: text(row.value), enabled: row.enabled !== false }));
  }

  function pairRow(row, disabled) {
    return `<div class="rest-pair" data-rest-pair>
      <label>Имя<input data-pair-name value="${esc(row.name)}" ${disabled}></label>
      <label>Значение<input data-pair-value value="${esc(row.value)}" ${disabled}></label>
      <label class="rest-pair-enabled"><input type="checkbox" data-pair-enabled ${row.enabled ? 'checked' : ''} ${disabled}> Включено</label>
      <button class="btn btn-ghost btn-sm" type="button" data-pair-remove ${disabled}>Убрать</button></div>`;
  }

  function pairFields(name, label, rows, writable) {
    const disabled = writable ? '' : 'disabled';
    return `<fieldset class="rest-request-section" data-rest-pairs="${name}"><legend>${label}</legend>
      <div data-pair-list>${pairs(rows).map(row => pairRow(row, disabled)).join('')}</div>
      ${writable ? '<button type="button" class="btn btn-outline btn-sm" data-pair-add>Добавить строку</button>' : ''}</fieldset>`;
  }

  function requestFields(entry, editable, author = false) {
    const source = entry || defaultRequest();
    const allowed = (name, aliases = []) => author || editable.includes(name) || aliases.some(n => editable.includes(n));
    const disabled = (name, aliases) => allowed(name, aliases) ? '' : 'disabled';
    const namedPath = source.pathTemplate || source.path || '/applications';
    const body = source.body || { mode: 'none' };
    return `<div class="rest-builder" data-rest-request>
      <div class="rest-request-line"><label class="field">Метод<select data-rest-field="method" ${disabled('method')}>${choices(methods.map(m => [m, m]), source.method)}</select></label>
        <label class="field">${author ? 'Шаблон пути' : 'Путь запроса'}<input data-rest-field="pathTemplate" value="${esc(namedPath)}" ${disabled('path', ['pathTemplate'])} spellcheck="false" autocomplete="off"></label></div>
      ${author || namedPath.includes('{') ? pairFields('pathParameters', 'Параметры пути', source.pathParameters, allowed('pathParameters', ['path'])) : ''}
      ${pairFields('query', 'Параметры запроса', source.query, allowed('query'))}
      ${pairFields('headers', 'Заголовки', source.headers, allowed('headers'))}
      <fieldset class="rest-request-section"><legend>Тело запроса</legend>
        <label class="field">Режим<select data-rest-field="bodyMode" ${disabled('body')}>${choices(bodyModes, body.mode)}</select></label>
        <div data-rest-raw ${body.mode === 'raw' ? '' : 'hidden'}>
          <label class="field">Content-Type<input data-rest-field="mediaType" value="${esc(body.mediaType || 'application/json')}" ${disabled('body')} spellcheck="false"></label>
          <label class="field">Исходное тело<textarea data-rest-field="rawText" ${disabled('body')} spellcheck="false">${esc(body.text)}</textarea></label>
        </div>
        <div data-rest-file ${body.mode === 'binary' || body.mode === 'multipart' ? '' : 'hidden'}>
          <label class="field">ID файла${author ? ' из библиотеки' : ' урока'}<input data-rest-field="assetId" value="${esc(body.assetId)}" ${disabled('body')} spellcheck="false" autocomplete="off"></label>
          <label class="field" data-rest-multipart ${body.mode === 'multipart' ? '' : 'hidden'}>Название вложения<input data-rest-field="fileTitle" value="${esc(body.title)}" ${disabled('body')} maxlength="120"></label>
        </div>
      </fieldset></div>`;
  }

  function readFields(host) {
    const get = name => host.querySelector(`[data-rest-field="${name}"]`).value;
    const group = type => [...(host.querySelector(`[data-rest-pairs="${type}"]`)?.querySelectorAll('[data-rest-pair]') || [])]
      .map(row => ({ name: row.querySelector('[data-pair-name]').value.trim(), value: row.querySelector('[data-pair-value]').value,
        enabled: row.querySelector('[data-pair-enabled]').checked })).filter(row => row.name);
    const mode = get('bodyMode');
    let body = { mode };
    if (mode === 'raw') body = { mode, mediaType: get('mediaType').trim(), text: get('rawText') };
    if (mode === 'binary') body = { mode, assetId: get('assetId').trim() };
    if (mode === 'multipart') body = { mode, assetId: get('assetId').trim(), title: get('fileTitle') };
    return { method: get('method'), pathTemplate: get('pathTemplate').trim(), pathParameters: group('pathParameters'),
      query: group('query'), headers: group('headers'), body };
  }

  function bindFields(host, change) {
    host.addEventListener('input', () => {
      const mode = host.querySelector('[data-rest-field="bodyMode"]').value;
      host.querySelector('[data-rest-raw]').hidden = mode !== 'raw';
      host.querySelector('[data-rest-file]').hidden = mode !== 'binary' && mode !== 'multipart';
      host.querySelector('[data-rest-multipart]').hidden = mode !== 'multipart';
      change();
    });
    host.addEventListener('click', event => {
      if (event.target.matches('[data-pair-add]')) {
        const wrapper = event.target.closest('[data-rest-pairs]').querySelector('[data-pair-list]');
        wrapper.insertAdjacentHTML('beforeend', pairRow({ name: '', value: '', enabled: true }, ''));
        wrapper.lastElementChild.querySelector('input').focus();
      }
      if (event.target.matches('[data-pair-remove]')) { event.target.closest('[data-rest-pair]').remove(); change(); }
    });
  }

  function expandPath(request) {
    const relative = request.pathTemplate.replace(/\{([A-Za-z][A-Za-z0-9_]*)\}/g, (placeholder, name) => {
      const parameter = request.pathParameters.find(item => item.name === name && item.enabled);
      if (!parameter || !parameter.value) throw { editorMessage: `Заполните параметр пути «${name}».` };
      return encodeURIComponent(parameter.value);
    });
    if (!/^\/(?!\/)/.test(relative) || /[?#\\{}\u0000-\u0020]/.test(relative)) {
      throw { editorMessage: 'Введите относительный путь учебного API. Для query используйте отдельные поля.' };
    }
    return relative;
  }

  function safeRequest(request) {
    return { ...request, headers: request.headers.filter(row => !sensitiveHeader.test(row.name)) };
  }

  function operationCommand(request, mode, credentialRef) {
    if (request.headers.some(row => row.enabled && sensitiveHeader.test(row.name))) {
      throw { editorMessage: 'Учебные данные авторизации укажите в отдельной панели.' };
    }
    return { kind: 'rest', method: request.method, path: expandPath(request), query: request.query, headers: safeRequest(request).headers,
      auth: { mode, ...(mode !== 'none' && credentialRef ? { credentialRef } : {}) }, body: request.body };
  }

  function widget(block, state, next, context = {}) {
    if (block.type !== 'lab.rest' || !block.rest) return undefined;
    const config = block.rest;
    const summary = `<h2>${esc(config.title)}</h2><p class="muted" data-rest-progress>${progress(block, state)}</p>
      ${AppMD.renderRestricted(config.instructions || '')}`;
    if (context.preview) return `<article class="course-rest" data-rest-preview="${esc(block.id)}">${summary}
      ${requestFields(config.starter, [])}${context.readOnly ? '' : `<button type="button" class="btn btn-outline" data-rest-preflight>Проверить авторский эталон</button>
      <p data-rest-preview-status role="status"></p><div data-rest-check aria-live="polite"></div>`}</article>`;
    if (state?.waived || context.readOnly || !context.run) {
      const action = !Api.user ? `<a class="btn btn-primary btn-sm" href="${esc(loginUrl(next))}">Войти для выполнения практики</a>`
        : !context.run ? '<button type="button" class="btn btn-primary btn-sm" data-enroll="lesson">Начать или продолжить прохождение</button>' : '';
      return `<article class="course-rest">${summary}${state?.waived || context.readOnly ? '' : action}</article>`;
    }
    const stages = (config.steps || []).map(step => [step.id, step.instruction]);
    const editable = config.editable || [];
    return `<article class="course-rest" data-rest="${esc(block.id)}">${summary}
      ${stages.length ? `<label class="field">Шаг<select data-rest-step>${choices(stages, stages[0][0])}</select></label>` : ''}
      ${(config.hints || []).length ? `<details><summary>Подсказки</summary><ul>${config.hints.map(hint => `<li>${AppMD.renderRestricted(hint)}</li>`).join('')}</ul></details>` : ''}
      <div class="rest-workspace"><div data-rest-controls>${requestFields(config.starter, editable)}
        <fieldset class="rest-request-section"><legend>Учебная авторизация</legend>
          <label class="field">Режим<select data-rest-auth ${editable.includes('auth') ? '' : 'disabled'}>${choices(Object.entries(authModes), 'none')}</select></label>
          <label class="field">Данные этой среды<select data-rest-credential disabled><option value="">Без данных</option></select></label>
          <button type="button" class="btn btn-outline btn-sm" data-rest-action="credentials" hidden>Получить учебные данные</button></fieldset>
        <div class="course-actions mt-16"><button type="button" class="btn btn-primary" data-rest-action="execute">Отправить запрос</button>
          <button type="button" class="btn btn-outline" data-rest-action="start">Начать практику</button>
          <button type="button" class="btn btn-outline" data-rest-action="check" hidden>Проверить решение</button></div>
        <div class="course-actions mt-16"><button type="button" class="btn btn-ghost btn-sm" data-rest-action="cancel" hidden>Отменить запрос</button>
          <button type="button" class="btn btn-ghost btn-sm" data-rest-action="reset" hidden>Сбросить среду</button>
          <button type="button" class="btn btn-ghost btn-sm" data-rest-action="close" hidden>Закрыть среду</button>
          <button type="button" class="btn btn-ghost btn-sm" data-rest-action="refresh" hidden>Обновить статус</button></div>
        <p data-rest-sync class="muted" aria-live="polite"></p><p data-rest-status role="status"></p></div>
      <div class="rest-response"><h3>Ответ учебного API</h3><p data-rest-http class="mono" aria-live="polite">Отправьте запрос, чтобы получить ответ.</p>
        <pre data-rest-response hidden></pre><div data-rest-download></div><div data-rest-check aria-live="polite"></div></div></div>
      <details class="mt-16"><summary>Запросы в этой вкладке</summary><ol data-rest-history></ol></details></article>`;
  }

  function progress(block, state) {
    if (state?.waived) return 'Исключён автором из обязательных';
    return `${block.required ? 'Обязательное' : 'Необязательное'} · ${state?.passed ? 'Зачтено' : 'Ожидает проверки'}`;
  }

  const pause = ms => new Promise(resolve => setTimeout(resolve, ms));

  async function poll(first, read, active) {
    let current = first;
    let failures = 0;
    for (let attempt = 0; active() && document.visibilityState !== 'hidden' && inflight.has(current?.status) && attempt < 15; attempt++) {
      await pause(2000 * (2 ** failures));
      if (!active() || document.visibilityState === 'hidden') break;
      try { current = await read(); failures = 0; }
      catch (error) {
        if ((error.status && error.status < 500 && error.status !== 429) || ++failures === 3) throw error;
      }
    }
    return current;
  }

  function outcomeOf(result) { return result?.outcome || result?.result?.outcome; }

  function assessment(outcome, rows, preview = false) {
    const labels = preview ? { passed: 'Авторский эталон прошёл', incorrect: 'Авторский эталон не прошёл', technical_error: 'Во время прогона произошла техническая ошибка' }
      : { passed: 'Практика зачтена', incorrect: 'Условия проверки пока не выполнены', technical_error: 'Проверку не удалось выполнить' };
    const criteria = { passed: 'Подтверждено', failed: 'Не выполнено', technical_error: 'Нет результата' };
    return `<h3>${labels[outcome] || (preview ? 'Ожидается результат эталона' : 'Проверка ещё выполняется')}</h3>${rows.length ? `<ul>${rows.map(row => `<li>${esc(row.message)}${criteria[row.state] ? ` — ${criteria[row.state]}` : ''}</li>`).join('')}</ul>` : ''}`;
  }

  function bindPreview(article, preview, isActive) {
    const button = article.querySelector('[data-rest-preflight]');
    if (!button) return;
    const status = article.querySelector('[data-rest-preview-status]');
    const feedback = article.querySelector('[data-rest-check]');
    const entry = `/api/admin/previews/${path(preview)}/blocks/${path(article.dataset.restPreview)}/rest-preflight`;
    let running, key;
    button.addEventListener('click', async () => {
      if (button.disabled || !isActive()) return;
      button.disabled = true;
      status.textContent = 'Проверка эталонных действий…';
      try {
        if (!running || !inflight.has(running.status)) {
          key ||= crypto.randomUUID();
          const accepted = await Api.post(entry, {}, { 'Idempotency-Key': key });
          running = { ...accepted, status: accepted.status || 'queued' };
          key = null;
        }
        const id = running.operationId || running.id;
        if (!id) throw { editorMessage: 'Сервер ещё не подтвердил запуск эталона.' };
        const read = () => Api.get(`/api/labs/operations/${path(id)}`);
        running = await poll(running, read, isActive);
        if (!isActive()) return;
        const result = outcomeOf(running) || (!inflight.has(running.status) ? 'technical_error' : undefined);
        feedback.innerHTML = assessment(result, running.result?.feedback || [], true);
        button.textContent = result ? 'Повторить прогон эталона' : 'Обновить результат эталона';
        status.textContent = '';
      } catch (error) {
        if (error.status && error.status < 500 && ![408, 429].includes(error.status)) key = null;
        if (isActive()) status.textContent = error.editorMessage || errorText(error);
      } finally { button.disabled = false; }
    });
  }

  function bind(article, block, context, onChecked, isActive) {
    const blockId = block.id;
    const owner = String(Api.user.id);
    const contextId = context.run.id;
    const prefix = `/api/learning/runs/${path(contextId)}`;
    const entry = `${prefix}/blocks/${path(blockId)}`;
    const draftKey = `analystgym:rest-draft:v1:${owner}:${contextId}:${blockId}`;
    const outbox = draftKey + ':operation';
    const statusLine = article.querySelector('[data-rest-status]');
    const syncLine = article.querySelector('[data-rest-sync]');
    const results = article.querySelector('[data-rest-response]');
    const headline = article.querySelector('[data-rest-http]');
    const feedback = article.querySelector('[data-rest-check]');
    const step = article.querySelector('[data-rest-step]');
    const auth = article.querySelector('[data-rest-auth]');
    const credential = article.querySelector('[data-rest-credential]');
    const actions = [...article.querySelectorAll('[data-rest-action]')];
    const pending = new Map();
    let session, operation, check, cutoff, busy = false, waived = false;
    let changed = false, draftVersion = 0, edits = 0, draftReady = false, draftConflict = false, saving;
    let timer, credentialMode;
    const usable = () => isActive() && String(Api.user?.id) === owner;
    const sessionPath = () => `/api/labs/sessions/${path(session.id)}`;
    const report = message => { if (usable()) statusLine.textContent = message; };

    function storedOperation() {
      try { return JSON.parse(localStorage.getItem(outbox)); }
      catch (error) { return null; }
    }

    function discardReceipt(receipt) {
      if (storedOperation()?.key !== receipt?.key) return;
      try { localStorage.removeItem(outbox); }
      catch (error) { /* Сохранённый ключ можно повторить без нового эффекта. */ }
    }

    async function send(scope, endpoint, payload) {
      const serialized = JSON.stringify(payload);
      const durable = scope === 'execute';
      const hash = durable && crypto.subtle ? [...new Uint8Array(await crypto.subtle.digest('SHA-256', new TextEncoder().encode(serialized)))]
        .map(byte => byte.toString(16).padStart(2, '0')).join('') : null;
      if (!usable()) throw { editorMessage: 'Аккаунт изменился.' };
      const previous = hash ? storedOperation() : null;
      if (previous && previous.sessionId === session?.id && previous.epoch === session?.epoch && !pending.has(scope)) {
        if (previous.hash !== hash) throw { editorMessage: 'Исход предыдущего запроса неизвестен. Восстановите его поля и учебную авторизацию либо сбросьте среду.' };
        pending.set(scope, { key: previous.key, identity: serialized });
      }
      if (pending.has(scope) && pending.get(scope).identity !== serialized) {
        throw { editorMessage: 'Исход предыдущего запроса неизвестен. Восстановите его поля либо сбросьте среду.' };
      }
      if (!pending.has(scope)) pending.set(scope, { key: crypto.randomUUID(), identity: serialized });
      const record = pending.get(scope);
      if (hash) {
        // В браузере остаются только хеш тела и ключ, без учебных данных авторизации.
        try { localStorage.setItem(outbox, JSON.stringify({ key: record.key, hash, sessionId: session.id, epoch: session.epoch })); }
        catch (error) { /* В этой вкладке точный запрос остаётся в памяти. */ }
      }
      try {
        const receipt = await Api.post(endpoint, payload, { 'Idempotency-Key': record.key });
        pending.delete(scope);
        if (durable) discardReceipt(record);
        return receipt;
      } catch (error) {
        if (error.status && error.status < 500 && ![408, 429].includes(error.status)) {
          pending.delete(scope);
          if (durable) discardReceipt(record);
        }
        throw error;
      }
    }

    function controls() {
      const ready = session?.status === 'ready';
      const opBusy = inflight.has(operation?.status);
      const checkBusy = check && inflight.has(check.status || 'queued') && !outcomeOf(check);
      const recover = session?.status === 'needs_recovery' || operation?.status === 'outcome_unknown';
      const rules = {
        execute: [false, !draftReady || draftConflict || recover || opBusy || checkBusy],
        check: [!ready, !draftReady || draftConflict || recover || opBusy || checkBusy || pending.has('execute')],
        credentials: [!ready || block.rest.trainingAuth === 'none', opBusy], cancel: [!opBusy, false],
        reset: [!(ready || recover), false], close: [!session || ['closed', 'expired'].includes(session.status), false],
        start: [ready, !draftReady || draftConflict || Boolean(recover)],
        refresh: [!session, false]
      };
      for (const button of actions) {
        const [hidden, disabled] = rules[button.dataset.restAction];
        button.hidden = hidden;
        button.disabled = waived || Boolean(disabled) || (busy && button.dataset.restAction !== 'cancel');
      }
      article.querySelector('[data-rest-request]').inert = busy || !draftReady;
      auth.closest('fieldset').inert = busy;
      if (step) step.closest('label').inert = busy || !draftReady;
    }

    function updateSession(value) {
      if (!value || !usable()) return;
      const changedEpoch = session && (value.id !== session.id || value.epoch !== session.epoch);
      if (changedEpoch) {
        operation = null; check = null; cutoff = null;
        credential.replaceChildren(new Option('Без данных', ''));
        credential.disabled = true;
        credentialMode = null;
        pending.delete('execute'); pending.delete('check');
        discardReceipt(storedOperation());
      }
      session = value;
      if (Object.hasOwn(value, 'lastAcceptedOperationId')) cutoff = value.lastAcceptedOperationId;
      report(sessionText[value.status] || 'Ожидаем состояние среды');
      controls();
    }

    async function ready() {
      if (!session || ['closed', 'expired', 'failed'].includes(session.status)) updateSession(await send('start', `${entry}/lab-sessions`, {}));
      if (!usable()) return false;
      const latest = await poll(session, () => Api.get(sessionPath()), usable);
      updateSession(latest);
      return session.status === 'ready';
    }

    function showHttp(result, op) {
      if (!usable()) return;
      const details = article.querySelector('[data-rest-download]');
      details.replaceChildren();
      if (!result || !Number.isInteger(result.httpStatus)) {
        headline.textContent = opText[op.status] || 'Ожидается результат операции';
        results.hidden = true;
        return;
      }
      headline.textContent = `HTTP ${result.httpStatus}${result.truncated ? ' · Ответ сокращён' : ''}`;
      const headers = (result.headers || []).filter(row => !sensitiveHeader.test(row.name)).map(row => `${row.name}: ${row.value}`);
      results.textContent = [...headers, '', result.body?.text ?? (result.httpStatus === 204 ? 'Тело отсутствует' : '')].join('\n');
      results.hidden = false;
      const file = result.body?.assetId;
      if (typeof file === 'string' && /^[a-f\d-]{36}$/i.test(file)) {
        const link = document.createElement('a'); link.href = LessonAsset(file); link.textContent = 'Скачать полученный файл'; details.append(link);
      } else if (Number.isInteger(result.body?.sizeBytes)) {
        const description = document.createElement('p');
        description.textContent = `Получен файл · ${result.body.sizeBytes} Б${result.body.sha256 ? ` · SHA-256 ${result.body.sha256}` : ''}`;
        details.append(description);
      }
    }

    async function settleOperation(first, record = false) {
      operation = first;
      const id = first.operationId || first.id;
      if (id) cutoff = id;
      controls();
      report(opText[first.status] || 'Запрос принят');
      const result = await poll(first, () => Api.get(`/api/labs/operations/${path(id)}`), usable);
      if (!usable()) return;
      operation = result;
      report(opText[result.status] || 'Ожидается результат операции');
      showHttp(result.result, result);
      if (record && !inflight.has(result.status)) {
        const item = document.createElement('li');
        item.textContent = result.result?.httpStatus ? `HTTP ${result.result.httpStatus}` : opText[result.status] || result.status;
        article.querySelector('[data-rest-history]').prepend(item);
      }
      if (result.status === 'outcome_unknown') updateSession(await Api.get(sessionPath()));
    }

    async function settleCheck(first) {
      check = first;
      const id = first.checkId || first.id;
      const operationPath = `/api/labs/operations/${path(id)}`;
      const checkPath = first.statusUrl === operationPath ? operationPath : `/api/learning/checks/${path(id)}`;
      check = await poll({ ...first, status: outcomeOf(first) || first.status || 'queued' }, async () => {
        const result = await Api.get(checkPath);
        return { ...result, checkId: id, statusUrl: checkPath, status: outcomeOf(result) || result.status || 'queued' };
      }, usable);
      if (!usable()) return;
      const outcome = outcomeOf(check) || (!inflight.has(check.status) ? 'technical_error' : undefined);
      const rows = check.feedback || check.result?.feedback || [];
      feedback.innerHTML = assessment(outcome, rows);
      if (outcome) await onChecked(blockId, outcome === 'passed', check);
    }

    function editorShape(serverRequest) {
      const source = block.rest.starter;
      if (!source?.pathTemplate?.includes('{') || !serverRequest.path) return { ...serverRequest, pathTemplate: serverRequest.path };
      const draftParts = serverRequest.path.split('/');
      const template = source.pathTemplate.split('/');
      if (draftParts.length !== template.length || template.some((part, index) => !part.includes('{') && part !== draftParts[index])) {
        return { ...serverRequest, pathTemplate: serverRequest.path };
      }
      const pathParameters = [];
      for (const [index, part] of template.entries()) {
        const parameter = /^\{([A-Za-z][A-Za-z0-9_]*)\}$/.exec(part);
        if (parameter) pathParameters.push({ name: parameter[1], value: decodeURIComponent(draftParts[index]), enabled: true });
      }
      return { ...serverRequest, pathTemplate: source.pathTemplate, pathParameters };
    }

    function applyDraft(payload) {
      const starter = article.querySelector('[data-rest-request]');
      if (!payload?.request) return;
      starter.outerHTML = requestFields(payload.request.pathTemplate ? payload.request : editorShape(payload.request), block.rest.editable || []);
      bindFields(article.querySelector('[data-rest-request]'), draftChange);
      if (step && [...step.options].some(item => item.value === payload.stepId)) step.value = payload.stepId;
    }

    function localCopy() {
      return { request: safeRequest(readFields(article.querySelector('[data-rest-request]'))), ...(step ? { stepId: step.value } : {}) };
    }

    function keepBackup() {
      try { localStorage.setItem(draftKey, JSON.stringify({ version: draftVersion, payload: localCopy() })); }
      catch (error) { /* Пользователь может скопировать запрос из формы. */ }
    }

    function eraseBackup(expected) {
      try {
        const local = JSON.parse(localStorage.getItem(draftKey));
        if (!expected || JSON.stringify(expected) === JSON.stringify(local?.payload)) localStorage.removeItem(draftKey);
      }
      catch (error) { /* Серверная версия уже доступна. */ }
    }

    function draftNotice(message, resolution) {
      if (!usable()) return;
      syncLine.replaceChildren(document.createTextNode(message));
      if (resolution) {
        const retry = document.createElement('button');
        retry.type = 'button'; retry.className = 'btn btn-outline btn-sm';
        retry.textContent = draftConflict ? 'Загрузить серверный черновик' : 'Повторить';
        retry.onclick = resolution;
        syncLine.append(' ', retry);
      }
    }

    async function loadDraft(useBackup) {
      try {
        const saved = await Api.get(`${entry}/draft`);
        if (!usable()) return;
        draftVersion = saved.version;
        draftReady = true;
        draftConflict = false;
        let local;
        if (useBackup) {
          try { local = JSON.parse(localStorage.getItem(draftKey)); }
          catch (error) { local = null; }
        }
        if (local?.payload) {
          applyDraft(local.payload);
          changed = true;
          draftConflict = local.version !== draftVersion;
          if (draftConflict) draftNotice('В этом браузере есть несохранённый запрос. На сервере уже другая версия.', resolveDraftConflict);
          else await flush();
        } else {
          changed = false;
          applyDraft(saved.payload);
          eraseBackup();
          draftNotice(saved.version ? 'Серверный черновик восстановлен.' : '');
        }
      } catch (error) {
        draftNotice(errorText(error), () => loadDraft(useBackup));
      } finally { if (usable()) controls(); }
    }

    async function resolveDraftConflict() {
      const agreed = await AppUI.confirm({ title: 'Восстановить серверную версию?', text: 'Текущий запрос в форме заменится сохранённым.' });
      if (agreed && usable()) await loadDraft(false);
    }

    async function flush(force = false) {
      clearTimeout(timer);
      if (!usable() || !draftReady || draftConflict) return false;
      if (saving) { if (!await saving) return false; return flush(force); }
      if (!changed && (!force || draftVersion > 0)) return true;
      const snapshot = localCopy();
      const observed = edits;
      let request;
      try {
        request = operationCommand(snapshot.request, 'none');
        delete request.auth;
      } catch (error) {
        draftNotice(error.editorMessage || 'Запрос ещё не сохранён.');
        return false;
      }
      draftNotice('Сохранение черновика…');
      saving = Api.put(`${entry}/draft`, { expectedVersion: draftVersion,
        payload: { request, ...(snapshot.stepId ? { stepId: snapshot.stepId } : {}) } }).then(saved => {
        if (!usable()) return false;
        draftVersion = saved.version;
        if (edits === observed) {
          changed = false;
          eraseBackup(snapshot);
          draftNotice('Черновик сохранён.');
        } else keepBackup();
        return true;
      }).catch(error => {
        if (!usable()) return false;
        draftConflict = error.status === 409;
        draftNotice(draftConflict ? 'Черновик изменился на другом устройстве. Ваш запрос остался в форме.' : 'Черновик не сохранён на сервере.',
          draftConflict ? resolveDraftConflict : () => flush(true));
        controls();
        return false;
      }).finally(() => { saving = null; });
      if (!await saving) return false;
      return changed ? flush(force) : true;
    }

    function draftChange() {
      if (!usable()) return;
      changed = true;
      edits++;
      keepBackup();
      clearTimeout(timer);
      if (!draftConflict && draftReady) {
        draftNotice('Черновик ещё не сохранён.');
        timer = setTimeout(() => flush(), 550);
      }
    }

    const handlers = {
      start: async () => { if (await flush(true)) await ready(); },
      execute: async () => {
        const command = operationCommand(readFields(article.querySelector('[data-rest-request]')), auth.value, credential.value);
        if (!await flush(true) || !await ready()) return;
        const first = await send('execute', `${sessionPath()}/operations`, { expectedEpoch: session.epoch, stepId: step?.value, command });
        await settleOperation(first, true);
      },
      check: async () => {
        if (!await flush(true) || !session || session.status !== 'ready') return;
        const first = await send('check', `${entry}/checks`, { sessionId: session.id, expectedEpoch: session.epoch, throughOperationId: cutoff ?? null });
        await settleCheck(first);
      },
      credentials: async () => {
        if (session?.status !== 'ready') return;
        const supplied = await Api.get(`${sessionPath()}/credentials`);
        if (!usable()) return;
        credentialMode = supplied.mode;
        credential.replaceChildren(new Option('Без данных', ''));
        if (supplied.readRef) credential.add(new Option('Доступ на чтение', supplied.readRef));
        if (supplied.writeRef) credential.add(new Option('Чтение и запись', supplied.writeRef));
        credential.disabled = auth.value !== credentialMode;
        report('Учебные данные доступны для этой среды.');
      },
      cancel: async () => {
        const id = operation?.operationId || operation?.id;
        if (!id) return;
        await send('cancel', `/api/labs/operations/${path(id)}/cancel`, {});
        operation = await Api.get(`/api/labs/operations/${path(id)}`);
        report(opText[operation.status] || 'Принят запрос отмены');
      },
      reset: async () => {
        if (!await AppUI.confirm({ title: 'Сбросить учебную среду?', text: 'Заявки вернутся к исходному набору. Введённый запрос и завершённые проверки сохранятся.' })) return;
        await send('reset', `${sessionPath()}/reset`, { expectedEpoch: session.epoch });
        updateSession(await poll(await Api.get(sessionPath()), () => Api.get(sessionPath()), usable));
      },
      close: async () => {
        if (!await AppUI.confirm({ title: 'Закрыть учебную среду?', text: 'Состояние заявок удалится. Запрос и завершённые проверки сохранятся.' })) return;
        await send('close', `${sessionPath()}/close`, { expectedEpoch: session.epoch });
        updateSession(await poll(await Api.get(sessionPath()), () => Api.get(sessionPath()), usable));
      },
      refresh: async () => {
        if (session) updateSession(await Api.get(sessionPath()));
        const id = operation?.operationId || operation?.id;
        if (id && inflight.has(operation?.status)) await settleOperation(await Api.get(`/api/labs/operations/${path(id)}`));
        if (check && !outcomeOf(check)) await settleCheck(check);
      }
    };

    for (const button of actions) button.addEventListener('click', async () => {
      const task = button.dataset.restAction;
      if (waived || !usable() || (busy && task !== 'cancel')) return;
      if (task !== 'cancel') busy = true;
      controls();
      try { await handlers[task](); }
      catch (error) { report(error.editorMessage || errorText(error)); }
      finally { if (task !== 'cancel') busy = false; controls(); }
    });
    bindFields(article.querySelector('[data-rest-request]'), draftChange);
    auth.addEventListener('input', () => { credential.disabled = auth.value !== credentialMode; });
    step?.addEventListener('input', draftChange);
    draftNotice('Загрузка черновика…');
    loadDraft(true);
    const saved = storedOperation();
    if (saved?.sessionId) Api.get(`/api/labs/sessions/${path(saved.sessionId)}`).then(value => {
      updateSession(value);
      if (value.status === 'ready') report('Исход предыдущей отправки неизвестен. Повторите её с теми же полями или сбросьте среду.');
    }).catch(() => {});
    controls();
    return { dirty: () => changed, flush,
      update(state) { waived = Boolean(state?.waived); article.querySelector('[data-rest-progress]').textContent = progress(block, state); controls(); } };
  }

  const LessonAsset = id => '/api/assets/' + path(id) + '/content';
  return { methods, authModes, choices, defaultRequest, requestFields, readFields, bindFields, operationCommand, widget, bind, bindPreview };
})();
