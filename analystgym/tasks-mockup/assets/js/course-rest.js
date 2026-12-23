/* Конструктор вызова учебного API applications@1 и управление своей средой. */
window.CourseRest = (function () {
  const { esc, path, loginUrl, errorText } = CourseLessons;
  const methods = ['GET', 'POST', 'PUT', 'PATCH', 'DELETE'];
  const authModes = { none: 'Без авторизации', bearer: 'Bearer', basic: 'Basic', api_key: 'API key' };
  const inflight = new Set(['creating', 'resetting', 'stopping', 'queued', 'running', 'pending']);
  const ended = new Set(['closed', 'expired', 'failed']);
  const sessionText = { creating: 'Запускаем для вас отдельный учебный сервер. Обычно это занимает пару секунд.', ready: 'Учебный сервер готов', resetting: 'Возвращаем учебный сервер в исходное состояние',
    stopping: 'Учебный сервер останавливается', needs_recovery: 'Учебный сервер остановился. Перезапустите его, чтобы продолжить.',
    expired: 'Учебный сервер выключился: истекло время работы', failed: 'Не удалось запустить учебный сервер', closed: 'Учебный сервер остановлен' };
  const opText = { queued: 'Запрос в очереди', running: 'Запрос выполняется', succeeded: 'Получен ответ API',
    rejected: 'Сервер отклонил запрос', failed: 'Техническая ошибка', timed_out: 'Превышено время операции',
    cancelled: 'Операция отменена', outcome_unknown: 'Сервер не подтвердил выполнение запроса. Он мог успеть изменить данные.' };
  const statusNames = { 200: 'OK', 201: 'Created', 202: 'Accepted', 204: 'No Content', 304: 'Not Modified', 400: 'Bad Request',
    401: 'Unauthorized', 403: 'Forbidden', 404: 'Not Found', 405: 'Method Not Allowed', 406: 'Not Acceptable', 409: 'Conflict',
    412: 'Precondition Failed', 413: 'Content Too Large', 415: 'Unsupported Media Type', 422: 'Unprocessable Content',
    429: 'Too Many Requests', 500: 'Internal Server Error', 502: 'Bad Gateway', 503: 'Service Unavailable', 504: 'Gateway Timeout' };
  const statusMeaning = code => code < 300 ? 'Запрос выполнен.' : code < 400 ? 'Сервер ответил без новых данных.'
    : code < 500 ? 'Сервер не принял запрос. Причину ищите в ответе.' : 'Ошибка на стороне сервера.';
  const sensitiveHeader = /^(?:authorization|proxy-authorization|cookie|set-cookie|x-api-key|x-lab-.*)$/i;
  const defaultRequest = () => ({ method: 'GET', pathTemplate: '/applications', pathParameters: [], query: [], headers: [], body: { mode: 'none' } });
  const bodyModes = [['none', 'Без тела'], ['raw', 'Текст'], ['binary', 'Двоичный файл'], ['multipart', 'Файл с названием (multipart)']];
  const text = value => value == null ? '' : String(value);
  // Название формата следует за Content-Type, чтобы ученик видел знакомое слово, а не термин raw.
  const rawLabel = mediaType => /[/+]json\b/i.test(mediaType) ? 'Текст (JSON)' : /[/+]xml\b/i.test(mediaType) ? 'Текст (XML)'
    : /x-www-form-urlencoded/i.test(mediaType) ? 'Текст (поля формы)' : 'Текст';

  function choices(values, current) {
    return values.map(([value, label]) => `<option value="${esc(value)}"${value === current ? ' selected' : ''}>${esc(label)}</option>`).join('');
  }

  function pairs(rows) {
    return (rows || []).map(row => ({ name: text(row.name), value: text(row.value), enabled: row.enabled !== false }));
  }

  let fieldSequence = 0;
  const fieldHints = {
    method: 'HTTP-метод задаёт действие: GET читает данные, POST отправляет их серверу.',
    path: 'Адрес ресурса внутри учебного API, например /token или /applications/1. Параметры после ? задаются отдельно.',
    bodyMode: 'Тело передаёт данные серверу. «Текст» отправляется без изменений; в Postman этот формат называется raw. Для обычного GET выберите «Без тела».',
    mediaType: 'Заголовок Content-Type сообщает серверу формат тела. application/x-www-form-urlencoded — поля формы, соединённые знаком &; application/json — JSON.',
    rawText: 'Данные, которые отправляются в теле HTTP-запроса. Их формат должен соответствовать Content-Type.',
    auth: 'Авторизация относится к текущему запросу. /token получает токен по реквизитам клиента; Bearer предъявляет уже выданный токен при чтении защищённого ресурса.',
    credential: 'Токен вашего учебного сервера. «Доступ на чтение» разрешает GET; «Чтение и запись» также разрешает изменения.',
    grant_type: 'Способ получения токена. client_credentials означает, что приложение получает токен по своим реквизитам, без входа пользователя.',
    client_id: 'Идентификатор учебного приложения. Для этого стенда: demo-client.',
    client_secret: 'Реквизит для проверки учебного приложения. В этом стенде: demo-secret. Это открытый учебный пример, не пароль вашего аккаунта.',
    scope: 'Запрашиваемые права токена: read — чтение; read write — чтение и запись. Несколько прав разделяются пробелом.'
  };
  const queryHints = { status: 'Статус заявки: NEW — новая, APPROVED — одобренная.',
    page: 'Номер страницы результатов. Первая страница имеет номер 1.',
    pageSize: 'Количество заявок на одной странице результатов.',
    sort: 'Порядок результатов: id — по возрастанию номера, -id — по убыванию, сначала новые заявки.' };
  const queryLabels = { status: 'Статус (status)', page: 'Страница (page)', pageSize: 'Заявок на странице (pageSize)', sort: 'Порядок (sort)' };

  function field(label, hint, control, attributes = '') {
    const id = `rest-field-${++fieldSequence}`;
    const input = control.replace(/^<(input|select|textarea)\b/, `<$1 id="${id}" aria-describedby="${id}-help"`);
    return `<div class="field" ${attributes}><div class="rest-field-label"><label for="${id}">${esc(label)}</label>
      <button type="button" class="rest-help" popovertarget="${id}-help" title="${esc(hint)}" aria-label="Подсказка: ${esc(label)}">?</button>
      <div class="rest-help-text" id="${id}-help" popover data-rest-tooltip role="tooltip">${esc(hint)}</div></div>${input}</div>`;
  }

  if (typeof document !== 'undefined') document.addEventListener('beforetoggle', event => {
    if (!event.target.matches('[data-rest-tooltip]') || event.newState !== 'open') return;
    const tooltip = event.target;
    const button = document.querySelector(`[popovertarget="${tooltip.id}"]`);
    const rect = button.getBoundingClientRect();
    const card = button.closest('.course-rest')?.getBoundingClientRect();
    const viewport = document.documentElement.clientWidth;
    const width = Math.max(120, Math.min(320, (card?.width || viewport) - 24, viewport - 24));
    tooltip.style.width = `${width}px`;
    tooltip.style.left = `${Math.max(12, Math.min(rect.left, Math.min(viewport, card?.right || viewport) - width - 12))}px`;
    tooltip.style.top = `${Math.min(rect.bottom + 8, window.innerHeight - 100)}px`;
    requestAnimationFrame(() => {
      if (tooltip.getBoundingClientRect().bottom > window.innerHeight - 12) {
        tooltip.style.top = `${Math.max(12, rect.top - tooltip.offsetHeight - 8)}px`;
      }
    });
  }, true);

  function pairRow(row, disabled, compact = false, section = 'query') {
    if (compact) {
      const header = section === 'headers';
      const label = (!header && queryLabels[row.name] || row.name) + (row.enabled ? '' : ' · не отправляется');
      const hint = header ? `Значение заголовка ${row.name}. Измените его по условию задания.`
        : queryHints[row.name] || `Значение параметра ${row.name} в адресе запроса. Измените его по условию задания.`;
      return `<div class="rest-pair rest-pair-value" data-rest-pair>
      <input data-pair-name type="hidden" value="${esc(row.name)}"><input data-pair-enabled type="checkbox" ${row.enabled ? 'checked' : ''} hidden>
      ${field(label, hint, `<input data-pair-value value="${esc(row.value)}" ${row.enabled ? disabled : 'disabled'} spellcheck="false">`)}</div>`;
    }
    return `<div class="rest-pair" data-rest-pair>
      ${field('Имя', 'Название параметра или заголовка, например status или Accept.', `<input data-pair-name value="${esc(row.name)}" ${disabled}>`)}
      ${field('Значение', 'Значение выбранного параметра, например APPROVED для status.', `<input data-pair-value value="${esc(row.value)}" ${disabled}>`)}
      ${field('Включено', 'Только включённые строки отправляются серверу.', `<input type="checkbox" data-pair-enabled ${row.enabled ? 'checked' : ''} ${disabled}>`)}
      <button class="btn btn-ghost btn-sm" type="button" data-pair-remove ${disabled}>Убрать</button></div>`;
  }

  function pairFields(name, label, rows, writable, compact = false) {
    // Без готовых строк и права их добавлять раздел пуст: на первом знакомстве он только сбивает.
    if ((!writable || compact) && !rows?.length) return '';
    const disabled = writable ? '' : 'disabled';
    return `<fieldset class="rest-request-section" data-rest-pairs="${name}"><legend>${label}</legend>
      <div data-pair-list>${pairs(rows).map(row => pairRow(row, disabled, compact, name)).join('')}</div>
      ${writable && !compact ? '<button type="button" class="btn btn-outline btn-sm" data-pair-add>Добавить строку</button>' : ''}</fieldset>`;
  }

  function requestFields(entry, editable, author = false, compact = false, fixedRows = [], modes = null) {
    const source = entry || defaultRequest();
    const allowed = (name, aliases = []) => author || editable.includes(name) || aliases.some(n => editable.includes(n));
    const disabled = (name, aliases) => allowed(name, aliases) ? '' : 'disabled';
    const namedPath = source.pathTemplate || source.path || '/applications';
    const body = source.body || { mode: 'none' };
    const formats = bodyModes.filter(([mode]) => author || !modes || modes.includes(mode))
      .map(([mode, label]) => [mode, mode === 'raw' ? rawLabel(body.mediaType || 'application/json') : label]);
    // Список из одного формата не даёт выбора, поэтому вместо него остаётся только само содержимое.
    const chooseFormat = allowed('body') && formats.length > 1;
    const prepared = compact && !allowed('method') && !allowed('path', ['pathTemplate', 'pathParameters']);
    const queryValues = compact && allowed('query') && source.query?.length > 0 && source.query.every(row => row.enabled !== false);
    const send = compact ? '<button type="button" class="btn btn-ghost btn-sm rest-send" data-rest-action="execute" aria-label="Отправить запрос"><span>Отправить<span class="rest-send-detail"> запрос</span></span></button>' : '';
    const headers = author ? source.headers : (source.headers || []).filter(row => !sensitiveHeader.test(row.name));
    return `<div class="rest-builder${compact ? ' rest-student-builder' : ''}" data-rest-request>
      ${prepared ? `<div class="rest-request-address"><code>${esc(source.method)} ${esc(namedPath)}</code>${send}</div>` : ''}
      <div class="rest-request-line" ${prepared ? 'hidden' : ''}>${field('Метод', fieldHints.method, `<select data-rest-field="method" ${disabled('method')}>${choices(methods.map(m => [m, m]), source.method)}</select>`)}
        ${field(author ? 'Шаблон пути' : 'Путь запроса', fieldHints.path, `<input data-rest-field="pathTemplate" value="${esc(namedPath)}" ${disabled('path', ['pathTemplate'])} spellcheck="false" autocomplete="off">`)}${prepared ? '' : send}</div>
      ${author || namedPath.includes('{') ? pairFields('pathParameters', 'Параметры пути', source.pathParameters, allowed('pathParameters', ['path'])) : ''}
      ${pairFields('query', 'Query-параметры', source.query, allowed('query'), queryValues || fixedRows.includes('query'))}
      ${pairFields('headers', 'Заголовки', headers, allowed('headers'), fixedRows.includes('headers'))}
      <fieldset class="rest-request-section" data-rest-content-type ${body.mode === 'raw' ? '' : 'hidden'}><legend>Заголовки${headers?.length || allowed('headers') && !fixedRows.includes('headers') ? ' тела' : ''}</legend>
        ${field('Content-Type', fieldHints.mediaType, `<input data-rest-field="mediaType" value="${esc(body.mediaType || 'application/json')}" ${disabled('body')} spellcheck="false">`)}</fieldset>
      <fieldset class="rest-request-section" ${!chooseFormat && body.mode === 'none' ? 'hidden' : ''}><legend>Тело запроса</legend>
        ${chooseFormat ? field('Формат тела', fieldHints.bodyMode, `<select data-rest-field="bodyMode">${choices(formats, body.mode)}</select>`)
          : `<input type="hidden" data-rest-field="bodyMode" value="${esc(body.mode)}">`}
        <div data-rest-raw ${body.mode === 'raw' ? '' : 'hidden'}>
          ${field('Содержимое', fieldHints.rawText, `<textarea data-rest-field="rawText" ${disabled('body')} rows="7" wrap="off" spellcheck="false" autocapitalize="off" autocomplete="off">${esc(body.text)}</textarea>`)}
        </div>
        <div data-rest-file ${body.mode === 'binary' || body.mode === 'multipart' ? '' : 'hidden'}>
          ${field(`ID файла${author ? ' из библиотеки' : ' урока'}`, 'Идентификатор файла, разрешённого для этого задания.', `<input data-rest-field="assetId" value="${esc(body.assetId)}" ${disabled('body')} spellcheck="false" autocomplete="off">`)}
          ${field('Название вложения', 'Короткое название файла, которое будет передано вместе с ним.', `<input data-rest-field="fileTitle" value="${esc(body.title)}" ${disabled('body')} maxlength="120">`, `data-rest-multipart ${body.mode === 'multipart' ? '' : 'hidden'}`)}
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
    host.addEventListener('input', event => {
      const mode = host.querySelector('[data-rest-field="bodyMode"]').value;
      host.querySelector('[data-rest-raw]').hidden = mode !== 'raw';
      host.querySelector('[data-rest-content-type]').hidden = mode !== 'raw';
      host.querySelector('[data-rest-file]').hidden = mode !== 'binary' && mode !== 'multipart';
      host.querySelector('[data-rest-multipart]').hidden = mode !== 'multipart';
      const rawOption = host.querySelector('[data-rest-field="bodyMode"] option[value="raw"]');
      if (rawOption) rawOption.textContent = rawLabel(host.querySelector('[data-rest-field="mediaType"]').value);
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
    const route = expandPath(request);
    // Реквизиты клиента передаются формой; полученный Bearer относится к следующему запросу ресурса.
    if (route === '/token') { mode = 'none'; credentialRef = null; }
    return { kind: 'rest', method: request.method, path: route, query: request.query, headers: safeRequest(request).headers,
      auth: { mode, ...(mode !== 'none' && credentialRef ? { credentialRef } : {}) }, body: request.body };
  }

  function requestBlock(block, request) {
    return { ...block, rest: { ...block.rest, title: request.title || `Запрос ${block.rest.steps.indexOf(request) + 1}`, instructions: request.instruction,
      starter: request.starter || block.rest.starter, editable: request.editable || block.rest.editable,
      fixedRows: request.fixedRows || block.rest.fixedRows, bodyModes: request.bodyModes || block.rest.bodyModes,
      steps: [request], hints: [] } };
  }

  // У запроса внутри цепочки своей шапки нет: прогресс показывает общая карточка.
  function showProgress(article, block, state) {
    const label = article.querySelector('[data-rest-progress]');
    if (!label) return;
    label.textContent = progress(block, state);
    article.classList.toggle('is-done', Boolean(state?.passed && !state.waived));
  }

  function widget(block, state, next, context = {}) {
    if (block.type !== 'lab.rest' || !block.rest) return undefined;
    const config = block.rest;
    const done = state?.passed && !state.waived ? ' is-done' : '';
    const summary = `${CourseLessons.activityHead(block.type, progress(block, state), 'data-rest-progress')}
      <h2>${esc(config.title)}</h2>
      ${AppMD.renderRestricted(config.instructions || '')}`;
    if (context.preview) return `<article class="course-rest activity-card" data-rest-preview="${esc(block.id)}">${summary}
      ${config.steps.length > 1 ? config.steps.map(request => `<section class="rest-call"><h3>${esc(request.title || 'HTTP-запрос')}</h3><p>${esc(request.instruction)}</p>${requestFields(request.starter || config.starter, [])}</section>`).join('') : requestFields(config.starter, [])}${context.readOnly ? '' : `<button type="button" class="btn btn-outline" data-rest-preflight>Проверить авторский эталон</button>
      <p data-rest-preview-status role="status"></p><div data-rest-check aria-live="polite"></div>`}</article>`;
    if (state?.waived || context.readOnly || !context.run) {
      const action = !Api.user ? `<a class="btn btn-primary btn-sm" href="${esc(loginUrl(next))}">Войти для выполнения практики</a>`
        : !context.run ? '<button type="button" class="btn btn-primary btn-sm" data-enroll="lesson">Начать или продолжить прохождение</button>' : '';
      return `<article class="course-rest activity-card${done}">${summary}${state?.waived || context.readOnly ? '' : action}</article>`;
    }
    if (!context.requestStep && config.steps.length > 1) {
      return `<article class="course-rest-group activity-card${done}" data-rest="${esc(block.id)}" data-rest-group>${summary}
        ${config.steps.map((request, index) => widget(requestBlock(block, request), state, next,
          { ...context, requestStep: request.id, requestIndex: index, requestCount: config.steps.length, authorization: request.authorization })).join('')}</article>`;
    }
    const editable = config.editable || [];
    const heading = context.requestStep ? `<h3>${esc(config.title)}</h3>${AppMD.renderRestricted(config.instructions || '')}` : summary;
    return `<article class="course-rest${context.requestStep ? ' rest-call' : ` activity-card${done}`}" ${context.requestStep ? `data-rest-call="${esc(context.requestStep)}"` : `data-rest="${esc(block.id)}"`}>${heading}
      ${context.requestStep ? '<p class="rest-call-wait" data-rest-wait hidden>Сначала выполните предыдущий запрос.</p>' : ''}
      ${(config.hints || []).length ? `<details><summary>Подсказки</summary><ul>${config.hints.map(hint => `<li>${AppMD.renderRestricted(hint)}</li>`).join('')}</ul></details>` : ''}
      <div class="rest-workspace"><div data-rest-controls>
        <div class="rest-recovery-notice" data-rest-recovery hidden role="status"><p data-rest-recovery-message></p>
          <button type="button" class="btn btn-outline btn-sm" data-rest-action="reset">Перезапустить учебный сервер</button></div>
        ${requestFields(config.starter, editable, false, true, config.fixedRows, config.bodyModes)}
        <fieldset class="rest-request-section" data-rest-auth-section><legend>Авторизация запроса</legend>
          <p class="muted" data-rest-auth-note hidden>Для /token Bearer не нужен. Реквизиты приложения передаются в полях client_id и client_secret.</p>
          <div data-rest-auth-controls>${field('Режим', fieldHints.auth, `<select data-rest-auth ${editable.includes('auth') ? '' : 'disabled'}>${choices(Object.entries(authModes), 'none')}</select>`)}
          ${field('Токен учебного сервера', fieldHints.credential, '<select data-rest-credential disabled><option value="">Без данных</option></select>', 'data-rest-credential-field')}
          <button type="button" class="btn btn-outline btn-sm" data-rest-action="credentials" hidden>Получить учебные данные</button></div></fieldset>
        <div class="course-actions"><button type="button" class="btn btn-outline" data-rest-action="start">Начать практику</button>
          <button type="button" class="btn btn-outline" data-rest-action="check" hidden>Проверить решение</button></div>
        <div class="course-actions rest-recovery"><button type="button" class="btn btn-outline btn-sm" data-rest-action="cancel" hidden>Отменить запрос</button>
          <button type="button" data-rest-action="close" hidden>Закрыть</button>
          <button type="button" class="btn btn-outline btn-sm" data-rest-action="refresh" hidden>Получить ответ</button></div></div>
      <div class="rest-result" data-rest-result>
        <div class="rest-response" hidden><p class="rest-response-status" data-rest-http aria-live="polite"></p>
          <pre data-rest-response tabindex="0" aria-label="Тело ответа" hidden></pre><div data-rest-download></div>
          <details data-rest-headers hidden><summary></summary><pre data-rest-response-headers></pre></details></div>
        <p class="rest-response-empty">Здесь появится ответ сервера</p>
        <p data-rest-sync class="muted" aria-live="polite"></p><p data-rest-status role="status"></p>
        <div data-rest-check aria-live="polite"></div></div></div><ol data-rest-history hidden></ol></article>`;
  }

  function progress(block, state) {
    if (state?.waived) return 'Исключён автором из обязательных';
    return `${block.required ? 'Обязательное' : 'Необязательное'} · ${state?.passed ? 'Зачтено' : 'Ожидает проверки'}`;
  }

  const pause = ms => new Promise(resolve => setTimeout(resolve, ms));

  // Обычно сервер справляется за доли секунды, поэтому первые вопросы частые, а дальше реже:
  // долгая операция не получает лишней нагрузки. В сумме ждём около 30 секунд.
  const pollDelays = [150, 200, 300, 500, 850, ...Array(14).fill(2000)];
  const pollDelay = (attempt, failures) => failures ? 2000 * (2 ** failures) : pollDelays[attempt];

  async function poll(first, read, active) {
    let current = first;
    let failures = 0;
    for (let attempt = 0; active() && document.visibilityState !== 'hidden' && inflight.has(current?.status) && attempt < pollDelays.length; attempt++) {
      await pause(pollDelay(attempt, failures));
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

  // Одна причина за раз: следующие условия часто не выполнены из-за первого.
  function mistake(rows) {
    const conditions = new Map();
    for (const row of rows) conditions.set(row.message, conditions.get(row.message) !== false && row.state === 'passed');
    const first = [...conditions].find(([, done]) => !done)?.[0];
    if (!first) return '<p>Ответ пока не соответствует заданию. Проверьте значения в полях и отправьте запрос ещё раз.</p>';
    const done = [...conditions.values()].filter(Boolean).length;
    return `<div class="rest-mistake"><p class="muted">Пока не выполнено условие:</p><p><strong>${esc(first)}</strong></p>
      <p class="muted">Сравните его с ответом сервера, исправьте запрос и отправьте ещё раз.</p></div>
      ${conditions.size > 1 ? `<details><summary>Все условия: выполнено ${done} из ${conditions.size}</summary><ul class="rest-conditions">${[...conditions]
        .map(([message, passed]) => `<li class="${passed ? 'is-done' : ''}"><span role="img" aria-label="${passed ? 'Выполнено' : 'Не выполнено'}">${passed ? '✓' : '○'}</span> ${esc(message)}</li>`).join('')}</ul></details>` : ''}`;
  }

  /** Прогоняет авторское решение тренажёра и ждёт итог. В отличие от poll работает и в свёрнутой вкладке. */
  async function rehearse(preview, placement, isActive) {
    let current = await Api.post(`/api/admin/previews/${path(preview)}/blocks/${path(placement)}/rest-preflight`, {}, { 'Idempotency-Key': crypto.randomUUID() });
    const id = current.operationId;
    current = { status: 'queued' };
    for (let attempt = 0; isActive() && inflight.has(current.status) && attempt < 90; attempt++) {
      await pause(attempt < 5 ? pollDelays[attempt] : 1000);
      try { current = await Api.get(`/api/labs/operations/${path(id)}`); }
      catch (error) { if (error.status && error.status < 500 && ![408, 429].includes(error.status)) throw error; }
    }
    const failed = (current.result?.feedback || []).find(row => row.state !== 'passed');
    return { outcome: outcomeOf(current) || 'technical_error', message: failed?.message || '' };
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
    if (article.hasAttribute('data-rest-group')) {
      const group = { listeners: new Set(), completed: new Set(), busy: false, inflight: false };
      const widgets = [...article.querySelectorAll('[data-rest-call]')].map((card, index) => {
        const request = block.rest.steps.find(item => item.id === card.dataset.restCall);
        return bind(card, requestBlock(block, request), { ...context, group, requestStep: request.id,
          requestIndex: index, requestCount: block.rest.steps.length, authorization: request.authorization }, onChecked, isActive);
      });
      return { dirty: () => widgets.some(widget => widget.dirty()), flush: async () => {
        for (const widget of widgets) if (!await widget.flush()) return false;
        return true;
      }, update(state) { showProgress(article, block, state); widgets.forEach(widget => widget.update(state)); } };
    }
    const group = context.group;
    const notifyGroup = () => group?.listeners.forEach(listener => listener());
    const blockId = block.id;
    const owner = String(Api.user.id);
    const contextId = context.run.id;
    const prefix = `/api/learning/runs/${path(contextId)}`;
    const entry = `${prefix}/blocks/${path(blockId)}`;
    const draftEndpoint = `${entry}/draft${context.requestStep ? '?stepId=' + path(context.requestStep) : ''}`;
    const draftKey = `analystgym:rest-draft:v1:${owner}:${contextId}:${blockId}${context.requestStep ? ':' + context.requestStep : ''}`;
    const outbox = draftKey + ':operation';
    const statusLine = article.querySelector('[data-rest-status]');
    const syncLine = article.querySelector('[data-rest-sync]');
    const results = article.querySelector('[data-rest-response]');
    const headline = article.querySelector('[data-rest-http]');
    const feedback = article.querySelector('[data-rest-check]');
    const step = { value: context.requestStep || block.rest.steps[0].id };
    const auth = article.querySelector('[data-rest-auth]');
    const credential = article.querySelector('[data-rest-credential]');
    const actions = [...article.querySelectorAll('[data-rest-action]')];
    const pending = new Map();
    let session, operation, check, cutoff, busy = false, waived = false;
    let changed = false, draftVersion = 0, edits = 0, draftReady = false, draftConflict = false, saving;
    let timer, credentialMode, issuedCredential, wasTokenRequest = false;
    const usable = () => isActive() && String(Api.user?.id) === owner;
    const sessionPath = () => `/api/labs/sessions/${path(session.id)}`;
    const report = message => { if (usable()) { statusLine.textContent = message; statusLine.hidden = !message; } };

    function tokenRequest() {
      return article.querySelector('[data-rest-field="pathTemplate"]').value.trim() === '/token';
    }

    function syncAuthorization() {
      const token = tokenRequest();
      const guided = context.authorization && context.authorization !== 'none';
      const prescribed = context.authorization != null;
      const note = article.querySelector('[data-rest-auth-note]');
      note.hidden = !token && !prescribed;
      // Показываем заголовок с тем самым токеном, который ученик только что получил; при других правах подставится другой.
      const issued = group?.issued?.scope === (context.authorization === 'write' ? 'read write' : 'read') ? group.issued.access_token : '';
      if (guided && block.rest.trainingAuth === 'bearer' && issued) {
        const header = document.createElement('code');
        header.textContent = `Authorization: Bearer ${issued}`;
        note.replaceChildren('Токен из ответа выше отправится в заголовке: ', header);
      } else if (guided) note.textContent = block.rest.trainingAuth === 'bearer'
        ? 'Bearer-токен из предыдущего блока будет передан автоматически.' : 'Учебные данные из предыдущего блока будут переданы автоматически.';
      else if (prescribed && !token) note.textContent = 'Для этого запроса авторизация не требуется.';
      article.querySelector('[data-rest-auth-controls]').hidden = token || prescribed;
      article.querySelector('[data-rest-auth-section]').hidden = token || block.rest.trainingAuth === 'none'
        && !(block.rest.editable || []).includes('auth');
      if (token || context.authorization === 'none') auth.value = 'none';
      else if (guided && group?.credentials) auth.value = group.credentials.mode;
      else if (wasTokenRequest && issuedCredential) auth.value = 'bearer';
      auth.disabled = token || !(block.rest.editable || []).includes('auth');
      article.querySelector('[data-rest-credential-field]').hidden = auth.value === 'none';
      credential.disabled = token || auth.value !== credentialMode;
      wasTokenRequest = token;
    }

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
        if (previous.hash !== hash) throw { editorMessage: 'Исход предыдущего запроса неизвестен. Восстановите его поля и учебную авторизацию либо перезапустите учебный сервер.' };
        pending.set(scope, { key: previous.key, identity: serialized });
      }
      if (pending.has(scope) && pending.get(scope).identity !== serialized) {
        throw { editorMessage: 'Исход предыдущего запроса неизвестен. Восстановите его поля либо перезапустите учебный сервер.' };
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
      syncAuthorization();
      const ready = session?.status === 'ready';
      const opBusy = inflight.has(operation?.status);
      const checkBusy = check && inflight.has(check.status || 'queued') && !outcomeOf(check);
      const recover = session?.status === 'needs_recovery' || operation?.status === 'outcome_unknown';
      const notice = article.querySelector('[data-rest-recovery]');
      notice.hidden = !recover || Boolean(group && context.requestIndex > 0);
      article.querySelector('[data-rest-recovery-message]').textContent = (operation?.status === 'outcome_unknown'
        ? 'Сервер не подтвердил выполнение запроса: изменения могли сохраниться. '
        : 'Учебный сервер остановился. ')
        + 'Нажмите «Перезапустить учебный сервер», чтобы продолжить. Заявки вернутся к исходным данным; текст запроса и результаты урока сохранятся.';
      const rules = {
        execute: [false, !draftReady || draftConflict || recover || opBusy || checkBusy || group?.busy || group?.inflight
          || (context.requestIndex > 0 && !group?.completed.has(context.requestIndex - 1))
          || (context.authorization && context.authorization !== 'none' && !group?.credentials)],
        check: [true, true],
        credentials: [!ready || block.rest.trainingAuth === 'none' || tokenRequest(), opBusy], cancel: [!opBusy, false],
        reset: [!recover, false], close: [true, true],
        start: [true, true],
        refresh: [!(opBusy || checkBusy) || busy, false]
      };
      for (const button of actions) {
        const [hidden, disabled] = rules[button.dataset.restAction];
        button.hidden = hidden;
        button.disabled = waived || Boolean(disabled) || (busy && button.dataset.restAction !== 'cancel');
        if (group && (button.dataset.restAction === 'start' || button.dataset.restAction === 'credentials'
            || button.dataset.restAction === 'check' && context.requestIndex < context.requestCount - 1)) button.hidden = true;
        if (group?.busy && button.dataset.restAction !== 'cancel') button.disabled = true;
      }
      const waiting = article.querySelector('[data-rest-wait]');
      if (waiting) waiting.hidden = !context.requestIndex || Boolean(group?.completed.has(context.requestIndex - 1));
      if (context.requestIndex > 0) article.classList.toggle('rest-call-pending', !group?.completed.has(context.requestIndex - 1));
      article.querySelector('[data-rest-request]').inert = busy || !draftReady;
      auth.closest('fieldset').inert = busy;
    }

    function updateSession(value) {
      if (!value || !usable()) return;
      const changedEpoch = session && (value.id !== session.id || value.epoch !== session.epoch);
      const previousStatus = session?.status;
      if (changedEpoch) {
        operation = null; check = null; cutoff = null;
        credential.replaceChildren(new Option('Без данных', ''));
        credential.disabled = true;
        credentialMode = null;
        issuedCredential = null;
        auth.value = 'none';
        pending.delete('execute'); pending.delete('check');
        discardReceipt(storedOperation());
        article.querySelector('.rest-response').hidden = true;
        results.textContent = '';
      }
      session = value;
      if (Object.hasOwn(value, 'lastAcceptedOperationId')) cutoff = value.lastAcceptedOperationId;
      if (value.status === 'needs_recovery' || value.status === 'ready' && previousStatus !== 'ready') report('');
      else if (value.status !== 'ready') report(sessionText[value.status] || 'Готовим запрос…');
      controls();
      if (group) {
        if (group.session && (group.session.id !== value.id || group.session.epoch !== value.epoch)
            || ended.has(value.status)) {
          group.completed.clear(); group.credentials = null; group.issued = null; group.cutoff = null; group.inflight = false;
        }
        group.session = value;
        notifyGroup();
      }
    }

    async function ready() {
      // Прежняя среда может ещё закрываться: тогда дожидаемся конца и готовим новую.
      for (let round = 0; round < 2; round++) {
        if (!session || ended.has(session.status)) updateSession(await send('start', `${entry}/lab-sessions`, {}));
        if (!usable()) return false;
        updateSession(await poll(session, () => Api.get(sessionPath()), usable));
        if (!session || !ended.has(session.status)) break;
      }
      return session?.status === 'ready';
    }

    // Среда пропадает без действий ученика: по времени, чтобы уступить место другому, или из-за перезапуска практики.
    // Сервер отказал до выполнения, поэтому тот же запрос можно безопасно отправить в новую среду.
    async function revive(command) {
      // Срок уже вышел, но первые доли секунды сервер ещё показывает среду готовой.
      const read = async () => {
        const value = await Api.get(sessionPath());
        return value.status === 'ready' ? { ...value, status: 'stopping' } : value;
      };
      updateSession(await poll(await read(), read, usable));
      if (!usable()) return false;
      const restarted = session.status === 'needs_recovery';
      if (restarted) {
        // Практика перезапустилась: прежняя среда пропала, поднимаем её заново из исходных данных.
        await send('reset', `${sessionPath()}/reset`, { expectedEpoch: session.epoch });
        updateSession(await poll(await Api.get(sessionPath()), () => Api.get(sessionPath()), usable));
        if (!usable()) return false;
      }
      const reason = restarted ? 'Практика перезапустилась.' : 'Вас долго не было, и учебный сервер выключился.';
      if (group && context.requestIndex > 0) {
        // Этот блок снова закрыт до первого запроса, поэтому причину показывает первый блок.
        report('');
        group.notice = `${reason} Отправьте этот запрос ещё раз, затем следующий: их текст сохранён.`;
        notifyGroup();
        return false;
      }
      if (command.auth.mode !== 'none' && !context.authorization) {
        throw { editorMessage: `${reason} Получите токен заново и повторите запрос: его текст сохранён.` };
      }
      return ready();
    }

    function showHttp(result, op) {
      if (!usable()) return;
      const details = article.querySelector('[data-rest-download]');
      details.replaceChildren();
      if (!result || !Number.isInteger(result.httpStatus)) {
        headline.textContent = opText[op.status] || 'Ожидается результат операции';
        results.hidden = true;
        article.querySelector('.rest-response').hidden = true;
        return;
      }
      article.querySelector('.rest-response').hidden = false;
      const code = document.createElement('strong');
      code.textContent = `HTTP ${result.httpStatus} ${statusNames[result.httpStatus] || ''}`.trim();
      code.className = result.httpStatus < 300 ? 'is-ok' : 'is-error';
      headline.replaceChildren(code, ' ', statusMeaning(result.httpStatus));
      const headers = (result.headers || []).filter(row => !sensitiveHeader.test(row.name)).map(row => `${row.name}: ${row.value}`);
      const headerDetails = article.querySelector('[data-rest-headers]');
      headerDetails.hidden = !headers.length;
      headerDetails.querySelector('summary').textContent = `Заголовки ответа (${headers.length})`;
      article.querySelector('[data-rest-response-headers]').textContent = headers.join('\n');
      const file = result.body?.assetId;
      let responseBody = result.body?.text || (file || Number.isInteger(result.body?.sizeBytes) ? '' : 'Сервер не прислал тело ответа');
      try { responseBody = JSON.stringify(JSON.parse(responseBody), null, 2); } catch (error) { /* Ответ не обязан быть JSON. */ }
      results.textContent = responseBody;
      results.hidden = !responseBody;
      if (typeof file === 'string' && /^[a-f\d-]{36}$/i.test(file)) {
        const link = document.createElement('a'); link.href = LessonAsset(file); link.textContent = 'Скачать полученный файл'; details.append(link);
      } else if (Number.isInteger(result.body?.sizeBytes)) {
        const description = document.createElement('p');
        description.textContent = `Получен файл · ${result.body.sizeBytes} Б${result.body.sha256 ? ` · SHA-256 ${result.body.sha256}` : ''}`;
        details.append(description);
      }
    }

    // На узком экране ответ стоит под длинной формой: без прокрутки кажется, что ничего не произошло.
    function revealResult() {
      const panel = article.querySelector('[data-rest-result]');
      const top = panel.getBoundingClientRect().top;
      // На телефоне шапка занимает две строки, поэтому берём её настоящую высоту.
      const header = document.getElementById('siteHeader')?.offsetHeight || 0;
      if (top >= header && top < window.innerHeight * 0.6) return;
      panel.style.scrollMarginTop = `${header + 16}px`;
      const calm = window.matchMedia('(prefers-reduced-motion: reduce)').matches;
      panel.scrollIntoView({ block: 'start', behavior: calm ? 'auto' : 'smooth' });
    }

    async function settleOperation(first, record = false) {
      operation = first;
      const id = first.operationId || first.id;
      if (id) cutoff = id;
      if (group) { group.cutoff = id; group.inflight = true; notifyGroup(); }
      controls();
      report(opText[first.status] || 'Запрос принят');
      const result = await poll(first, () => Api.get(`/api/labs/operations/${path(id)}`), usable);
      if (!usable()) return;
      operation = result;
      report(result.result?.httpStatus ? '' : opText[result.status] || 'Ожидается результат операции');
      showHttp(result.result, result);
      if (group) {
        group.inflight = inflight.has(result.status);
        if (result.result?.httpStatus >= 200 && result.result.httpStatus < 300) group.completed.add(context.requestIndex);
        notifyGroup();
      }
      // Сначала убираем кнопки ожидания над ответом, иначе они сдвинут его уже после прокрутки.
      controls();
      // При неизвестном исходе следующее действие находится в уведомлении над формой.
      if (record && result.status !== 'outcome_unknown') revealResult();
      if (record && !inflight.has(result.status)) {
        const item = document.createElement('li');
        item.textContent = result.result?.httpStatus ? `HTTP ${result.result.httpStatus}` : opText[result.status] || result.status;
        article.querySelector('[data-rest-history]').prepend(item);
      }
      if (result.status === 'outcome_unknown') updateSession(await Api.get(sessionPath()));
      return result;
    }

    async function settleCheck(first) {
      check = first;
      if (group) { group.inflight = true; notifyGroup(); }
      const id = first.checkId || first.id;
      const operationPath = `/api/labs/operations/${path(id)}`;
      const checkPath = first.statusUrl === operationPath ? operationPath : `/api/learning/checks/${path(id)}`;
      check = await poll({ ...first, status: outcomeOf(first) || first.status || 'queued' }, async () => {
        const result = await Api.get(checkPath);
        return { ...result, checkId: id, statusUrl: checkPath, status: outcomeOf(result) || result.status || 'queued' };
      }, usable);
      if (!usable()) return;
      if (group) { group.inflight = inflight.has(check.status); notifyGroup(); }
      const outcome = outcomeOf(check) || (!inflight.has(check.status) ? 'technical_error' : undefined);
      const rows = check.feedback || check.result?.feedback || [];
      feedback.innerHTML = outcome === 'passed' ? '<p class="rest-success">✓ Практика выполнена. Можно продолжать урок.</p>'
        : outcome === 'incorrect' ? mistake(rows) : assessment(outcome, rows);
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
      const execute = article.querySelector('[data-rest-action="execute"]');
      starter.outerHTML = requestFields(payload.request.pathTemplate ? payload.request : editorShape(payload.request), block.rest.editable || [], false, true, block.rest.fixedRows, block.rest.bodyModes);
      article.querySelector('[data-rest-action="execute"]').replaceWith(execute);
      bindFields(article.querySelector('[data-rest-request]'), draftChange);
      if (!context.requestStep && block.rest.steps.some(item => item.id === payload.stepId)) step.value = payload.stepId;
      syncAuthorization();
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
      syncLine.hidden = !message;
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
        const saved = await Api.get(draftEndpoint);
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
          draftNotice('');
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
        // Черновик сохраняет и незавершённый адрес; исполняемость проверяется при отправке.
        let route;
        try { route = expandPath(snapshot.request); } catch (error) { route = snapshot.request.pathTemplate; }
        request = { kind: 'rest', method: snapshot.request.method, path: route,
          query: snapshot.request.query, headers: snapshot.request.headers, body: snapshot.request.body };
      } catch (error) {
        draftNotice(error.editorMessage || 'Запрос ещё не сохранён.');
        return false;
      }
      saving = Api.put(draftEndpoint, { expectedVersion: draftVersion,
        payload: { request, ...(snapshot.stepId ? { stepId: snapshot.stepId } : {}) } }).then(saved => {
        if (!usable()) return false;
        draftVersion = saved.version;
        if (edits === observed) {
          changed = false;
          eraseBackup(snapshot);
          draftNotice('');
        } else keepBackup();
        return true;
      }).catch(error => {
        if (!usable()) return false;
        draftConflict = error.status === 409;
        const fields = error.body?.error?.fieldErrors || error.body?.errors || [];
        const reason = fields.map(item => item.message).filter(Boolean).join(' ');
        draftNotice(draftConflict ? 'Запрос изменён в другой вкладке. Ваши данные остались здесь.' : `Не удалось сохранить запрос. ${reason || errorText(error)} Ваши данные остались в этом браузере.`,
          draftConflict ? resolveDraftConflict : () => flush(true));
        controls();
        return false;
      }).finally(() => { saving = null; });
      if (!await saving) return false;
      return changed ? flush(force) : true;
    }

    function draftChange() {
      if (!usable()) return;
      syncAuthorization();
      changed = true;
      edits++;
      keepBackup();
      clearTimeout(timer);
      if (!draftConflict && draftReady) {
        timer = setTimeout(() => flush(), 550);
      }
    }

    const handlers = {
      start: async () => { if (await flush(true)) await ready(); },
      execute: async () => {
        // Прошлый ответ рядом с новой ошибкой читается как результат этой отправки.
        article.querySelector('.rest-response').hidden = true;
        feedback.replaceChildren();
        report('Отправляем запрос…');
        if (!await flush(true)) { report(''); revealResult(); return; }
        if (!await ready()) return;
        // Подготовка новой среды может заменить ссылки на учебный токен.
        const authorize = async () => {
          if (!tokenRequest() && context.authorization && context.authorization !== 'none' && !group?.credentials) await handlers.credentials();
          return operationCommand(readFields(article.querySelector('[data-rest-request]')), auth.value, credential.value);
        };
        const submit = value => send('execute', `${sessionPath()}/operations`, { expectedEpoch: session.epoch, stepId: step?.value, command: value });
        let command = await authorize();
        let first;
        try { first = await submit(command); }
        catch (error) {
          if (!['session_expired', 'session_recovery_required'].includes(error.body?.error?.code)) throw error;
          if (!await revive(command)) return;
          command = await authorize();
          first = await submit(command);
        }
        const completed = await settleOperation(first, true);
        if (usable() && command.method === 'POST' && command.path === '/token'
            && completed?.result?.httpStatus === 200 && block.rest.trainingAuth === 'bearer') {
          // Токен показан ученику, а запрос уходит со ссылкой на него: в черновики значение не попадает.
          const issued = JSON.parse(completed.result.body.text);
          if (group) group.issued = issued;
          const supplied = await handlers.credentials();
          if (!usable() || !supplied) return;
          issuedCredential = issued.scope === 'read write' ? supplied.writeRef : supplied.readRef;
          credential.value = issuedCredential;
          syncAuthorization();
          report(group ? 'Токен получен. Теперь выполните следующий запрос ниже.'
            : 'Токен получен. Укажите путь защищённого ресурса — Bearer будет выбран для этого запроса.');
        }
        if (usable() && completed?.result?.httpStatus && (!group || context.requestIndex === context.requestCount - 1)) {
          report('Проверяем результат…');
          await handlers.check();
          report('');
        }
      },
      check: async () => {
        if (!await flush(true) || !session || session.status !== 'ready') return;
        const first = await send('check', `${entry}/checks`, { sessionId: session.id, expectedEpoch: session.epoch, throughOperationId: group?.cutoff ?? cutoff ?? null });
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
        if (group) { group.credentials = supplied; notifyGroup(); }
        return supplied;
      },
      cancel: async () => {
        const id = operation?.operationId || operation?.id;
        if (!id) return;
        await send('cancel', `/api/labs/operations/${path(id)}/cancel`, {});
        operation = await Api.get(`/api/labs/operations/${path(id)}`);
        report(opText[operation.status] || 'Принят запрос отмены');
      },
      reset: async () => {
        if (!await flush(true)) return;
        if (!await AppUI.confirm({ title: 'Перезапустить учебный сервер?', text: 'Заявки вернутся к исходным данным. Текст запроса и результаты урока сохранятся. После перезапуска повторите запрос на получение токена, если он используется в задании.' })) return;
        await send('reset', `${sessionPath()}/reset`, { expectedEpoch: session.epoch });
        updateSession(await poll(await Api.get(sessionPath()), () => Api.get(sessionPath()), usable));
        if (session.status === 'ready') report('Учебный сервер перезапущен. Повторите запрос; для доступа с токеном сначала получите его заново.');
      },
      close: async () => {
        if (!await AppUI.confirm({ title: 'Остановить учебный сервер?', text: 'Состояние заявок удалится. Запрос и завершённые проверки сохранятся.' })) return;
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
      if (waived || !usable() || ((busy || group?.busy) && task !== 'cancel')) return;
      if (task !== 'cancel') { busy = true; if (group) group.busy = true; notifyGroup(); }
      controls();
      try { await handlers[task](); }
      catch (error) {
        report(error.editorMessage || errorText(error));
        if (task === 'execute' && usable()) revealResult();
      } finally {
        if (task !== 'cancel') { busy = false; if (group) group.busy = false; notifyGroup(); }
        controls();
        // Блокировка формы на время отправки сбрасывает фокус: возвращаем его, если человек не ушёл дальше.
        if (task === 'execute' && usable() && document.activeElement === document.body) button.focus({ preventScroll: true });
      }
    });
    bindFields(article.querySelector('[data-rest-request]'), draftChange);
    auth.addEventListener('input', syncAuthorization);
    if (group) group.listeners.add(() => {
      if (session && group.session && (session.id !== group.session.id || session.epoch !== group.session.epoch)) {
        operation = null; check = null; cutoff = null; issuedCredential = null; credentialMode = null;
        pending.clear(); discardReceipt(storedOperation());
        article.querySelector('.rest-response').hidden = true;
        results.textContent = '';
      }
      session = group.session;
      if (group.notice && context.requestIndex === 0) {
        article.querySelector('.rest-response').hidden = true;
        report(group.notice);
        group.notice = null;
        revealResult();
      }
      const supplied = group.credentials;
      if (supplied) {
        credentialMode = supplied.mode;
        credential.replaceChildren(new Option('Без данных', ''));
        if (supplied.readRef) credential.add(new Option('Доступ на чтение', supplied.readRef));
        if (supplied.writeRef) credential.add(new Option('Чтение и запись', supplied.writeRef));
        credential.value = context.authorization === 'write' ? supplied.writeRef : supplied.readRef;
      } else { credential.replaceChildren(new Option('Без данных', '')); auth.value = 'none'; }
      controls();
    });
    draftNotice('');
    loadDraft(true);
    const saved = storedOperation();
    if (saved?.sessionId) Api.get(`/api/labs/sessions/${path(saved.sessionId)}`).then(value => {
      updateSession(value);
      if (value.status === 'ready') report('Исход предыдущей отправки неизвестен. Повторите её с теми же полями или перезапустите учебный сервер.');
    }).catch(() => {});
    controls();
    return { dirty: () => changed, flush,
      update(state) { waived = Boolean(state?.waived); showProgress(article, block, state); controls(); } };
  }

  const LessonAsset = id => '/api/assets/' + path(id) + '/content';
  return { methods, authModes, bodyModes, choices, defaultRequest, requestFields, readFields, bindFields, operationCommand, mistake, pollDelay, rehearse, widget, bind, bindPreview };
})();
