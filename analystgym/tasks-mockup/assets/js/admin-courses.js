/* Редакторская программы, документов и публикации через серверный API. */
(function () {
  const { esc, path, query, loginUrl, types, views, asset, renderDocument, tabs, errorText, fieldErrors } = CourseLessons;
  const root = '/api/admin/courses';
  const params = new URLSearchParams(location.search);
  const route = { id: params.get('id'), lesson: params.get('lesson'), module: params.get('module'), preview: params.get('preview'),
    previewVersion: params.get('previewVersion'), view: params.get('view') };
  let editor, pane, status, course, documentDraft, ordered, dirty = false, busy = false, stopped = false;
  let preflight, authorDialog, restLibraryAvailable = false;
  let releases = [];
  let draftPreview = false, uploadsPending = 0;
  const richEditors = new Map();
  const visualTypes = new Set(['text', 'table', 'image', 'video', 'callout']);
  const glyph = name => LessonEditor.icon(name);
  const typeLabel = block => visualTypes.has(block.type) ? 'Текст' : types[block.type] || block.type;
  const requests = new Map();
  const page = (options = {}) => 'admin-courses.html?' + query(options);
  const base = () => `${root}/${path(course.id)}`;
  const lessonDocument = () => `${base()}/lessons/${path(route.lesson)}/document`;
  const lessonImport = () => `${base()}/lessons/${path(route.lesson)}/import`;
  const expected = fields => ({ expectedVersion: course.version, ...fields });
  const button = (label, action, value = '', style = 'btn-outline btn-sm') => `<button type="button" class="btn ${style}" data-action="${action}" data-value="${esc(value)}">${label}</button>`;
  const link = (label, options, style = 'btn-outline btn-sm') => `<a class="btn ${style}" href="${esc(page(options))}">${label}</a>`;
  const submit = label => `<button type="submit" class="btn btn-primary">${label}</button>`;
  const lines = value => value.split(/\r?\n/).map(line => line.trim()).filter(Boolean);

  function field(name, label, value = '', settings = '') {
    const input = `${name}-${crypto.randomUUID()}`;
    return `<div class="field"><label for="${input}">${label}</label><input id="${input}" name="${name}" value="${esc(value)}" ${settings}></div>`;
  }

  function area(name, label, value = '', settings = '') {
    const input = `${name}-${crypto.randomUUID()}`;
    return `<div class="field"><label for="${input}">${label}</label><textarea id="${input}" name="${name}" ${settings}>${esc(value)}</textarea></div>`;
  }

  function select(name, label, values, selected) {
    const input = `${name}-${crypto.randomUUID()}`;
    return `<div class="field"><label for="${input}">${label}</label><select id="${input}" name="${name}">${values.map(([value, text]) => `<option value="${esc(value)}" ${value === selected ? 'selected' : ''}>${esc(text)}</option>`).join('')}</select></div>`;
  }

  function markDirty() {
    if (dirty) return;
    dirty = true;
    status.textContent = 'Изменения ещё не сохранены.';
    updateSaveState();
  }

  function updateSaveState() {
    const label = pane.querySelector('[data-save-state]');
    if (label) { label.textContent = dirty ? 'Есть несохранённые изменения' : 'Все изменения сохранены'; label.dataset.dirty = String(dirty); }
  }

  function confirmDiscard() {
    return !dirty || AppUI.confirm({ title: 'Оставить изменения?', text: 'Несохранённые правки исчезнут при переходе.', confirmText: 'Продолжить переход', cancelText: 'Вернуться к правкам' });
  }

  function show(message, errors = [], isError = false) {
    status.setAttribute('role', isError ? 'alert' : 'status');
    status.innerHTML = `<p>${esc(message)}</p>${fieldErrors(errors)}`;
  }

  async function guarded(action, waiting = 'Сохранение…') {
    if (busy || stopped) return;
    busy = true;
    pane.inert = true;
    show(waiting);
    try { await action(); }
    catch (error) {
      if (stopped) return;
      show(errorText(error), error.body?.error?.fieldErrors || error.body?.fieldErrors, true);
      if (error.status === 409) {
        status.insertAdjacentHTML('beforeend', `<div class="course-actions">${button('Скопировать правки', 'copy-changes')}${button('Загрузить актуальную версию', 'reload')}</div>`);
      }
    } finally {
      busy = false;
      pane.inert = false;
    }
  }

  async function command(endpoint, body) {
    const fingerprint = endpoint + '\n' + JSON.stringify(body);
    if (!requests.has(fingerprint)) requests.set(fingerprint, crypto.randomUUID());
    try {
      const result = await Api.post(endpoint, body, { 'Idempotency-Key': requests.get(fingerprint) });
      requests.delete(fingerprint);
      return result;
    } catch (error) {
      if (error.status && error.status < 500 && ![408, 429].includes(error.status)) requests.delete(fingerprint);
      throw error;
    }
  }

  function saveForm(handler) {
    const form = pane.querySelector('form');
    form.addEventListener('submit', event => {
      event.preventDefault();
      const values = Object.fromEntries(new FormData(form));
      guarded(() => handler(values));
    });
  }

  function changed(update, render) {
    course = update;
    dirty = false;
    preflight = null;
    render?.();
    updateSaveState();
    show(`Сохранено · версия ${course.version} · ${new Date().toLocaleTimeString('ru-RU')}`);
  }

  function top() {
    return `<div class="panel"><h2>${esc(course?.title || 'Курсы')}</h2><nav class="course-editor-list" aria-label="Разделы редакторской">
      ${link('Все курсы')}${course ? link('Программа', { id: course.id }) + link('Настройки курса', { id: course.id, view: 'settings' }) +
        link('Публикация', { id: course.id, view: 'publish' }) : ''}
      </nav></div>`;
  }

  function setPane(content) {
    if (stopped) return;
    for (const instance of richEditors.values()) instance.destroy();
    richEditors.clear();
    editor.querySelector('aside').innerHTML = top();
    pane.innerHTML = content;
  }

  async function catalog() {
    const response = await Api.get(root);
    const courses = Array.isArray(response) ? response : response.items;
    setPane(`<div class="panel"><h2>Курсы</h2>${link('Создать курс', { view: 'new' }, 'btn-primary')}
      ${courses.length ? `<ul class="course-editor-list">${courses.map(item => `<li class="course-editor-card"><h3>${esc(item.title)}</h3><p class="muted">${item.currentReleaseId ? 'Есть опубликованная версия' : 'Черновик'}</p>${link('Открыть программу', { id: item.id })}</li>`).join('')}</ul>` : '<p class="muted mt-16">Курсов пока нет.</p>'}</div>`);
  }

  function courseForm() {
    const item = course || {};
    setPane(`<div class="panel"><h2>${course ? 'Настройки курса' : 'Новый курс'}</h2><form>
      ${field('title', 'Название', item.title, 'required')}
      ${field('slug', 'Адрес латиницей', item.slug, 'required pattern="[a-z0-9]+(?:-[a-z0-9]+)*"')}
      ${area('description', 'Описание', item.description)}${area('audience', 'Для кого этот курс', item.audience)}
      ${area('outcomes', 'Результаты обучения, по одному на строку', item.outcomes?.join('\n'))}
      <div class="course-actions">${submit(course ? 'Сохранить настройки' : 'Создать курс')}${course ? link('Копировать курс', { id: course.id, view: 'clone' }) : ''}</div>
      </form></div>`);
    saveForm(async values => {
      const data = { ...values, outcomes: lines(values.outcomes) };
      if (course) changed(await Api.put(`${base()}/draft`, expected(data)), courseForm);
      else {
        const created = await command(root, data);
        dirty = false;
        location.href = page({ id: created.id });
      }
    });
  }

  function cloneCourse() {
    setPane(`<div class="panel"><h2>Копировать курс</h2><form>
      ${field('title', 'Название копии', `${course.title} (копия)`, 'required')}
      ${field('slug', 'Адрес копии', `${course.slug}-copy`, 'required pattern="[a-z0-9]+(?:-[a-z0-9]+)*"')}
      ${select('activityMode', 'Задания в копии', [['copy', 'Скопировать задания'], ['reuse', 'Сохранить закреплённые редакции']], 'copy')}
      ${submit('Создать копию')}</form></div>`);
    saveForm(async values => {
      const result = await command(`${base()}/clone`, expected(values));
      dirty = false;
      location.href = page({ id: result.id });
    });
  }

  function program(reset = true) {
    if (reset) ordered = structuredClone(course.modules);
    const moveSelect = (module, lesson) => `<label>Перенести в модуль <select data-move-lesson="${esc(lesson.id)}">
      ${ordered.map(item => `<option value="${esc(item.id)}" ${item.id === module.id ? 'selected' : ''}>${esc(item.title)}</option>`).join('')}</select></label>`;
    setPane(`<div class="panel course-editor-section"><h2>Программа</h2><p class="muted">Черновик · версия ${esc(course.version)}</p>
      <div class="course-actions">${link('Добавить модуль', { id: course.id, view: 'module' }, 'btn-primary')}${button('Сохранить порядок', 'save-order')}${button('Отменить перестановку', 'cancel-order', '', 'btn-ghost btn-sm')}</div></div>
      ${ordered.length ? ordered.map((module, index) => `<section class="panel course-editor-section">
        <header class="course-editor-card" data-drop-module="${esc(module.id)}"><h3><span draggable="true" data-drag-module="${esc(module.id)}">${esc(module.title)}</span></h3><div class="course-actions">
          ${index > 0 ? button('↑ Модуль', 'module-up', module.id) : ''}${index + 1 < ordered.length ? button('↓ Модуль', 'module-down', module.id) : ''}
          ${link('Настроить модуль', { id: course.id, view: 'module', module: module.id })}${link('Добавить урок', { id: course.id, view: 'lesson', module: module.id })}</div></header>
        <ol class="course-editor-list">${module.lessons.map((lesson, position) => `<li class="course-editor-card" data-drop-lesson="${esc(lesson.id)}">
          <h3><span draggable="true" data-drag-lesson="${esc(lesson.id)}">${esc(lesson.title)}</span></h3>
          <div class="course-actions">${link('Открыть документ', { id: course.id, lesson: lesson.id }, 'btn-primary btn-sm')}
          ${link('Настройки урока', { id: course.id, view: 'lesson', module: module.id, lesson: lesson.id })}
          ${position > 0 ? button('↑ Урок', 'lesson-up', lesson.id) : ''}${position + 1 < module.lessons.length ? button('↓ Урок', 'lesson-down', lesson.id) : ''}</div>
          ${ordered.length > 1 ? moveSelect(module, lesson) : ''}</li>`).join('')}</ol>
        ${module.lessons.length ? '' : '<p class="muted">В модуле ещё нет уроков.</p>'}</section>`).join('') : '<p class="muted">Добавьте первый модуль программы.</p>'}`);
  }

  function programPayload() {
    return ordered.map(module => ({ id: module.id, lessonIds: module.lessons.map(lesson => lesson.id) }));
  }

  function move(list, from, to) {
    if (from < 0 || to < 0 || to >= list.length || to === from) return;
    list.splice(to, 0, list.splice(from, 1)[0]);
  }

  function findLesson(id) {
    const module = ordered.find(item => item.lessons.some(lesson => lesson.id === id));
    return { module, position: module?.lessons.findIndex(lesson => lesson.id === id) };
  }

  function moveLesson(id, moduleId, targetId) {
    const { module, position } = findLesson(id);
    const target = ordered.find(item => item.id === moduleId);
    if (!module || !target || id === targetId) return;
    const to = targetId ? target.lessons.findIndex(lesson => lesson.id === targetId) : target.lessons.length;
    if (target === module) move(module.lessons, position, Math.min(to, module.lessons.length - 1));
    else target.lessons.splice(to, 0, module.lessons.splice(position, 1)[0]);
    markDirty();
    program(false);
  }

  function moduleForm() {
    const item = course.modules.find(module => module.id === route.module);
    if (route.module && !item) { setPane('<p role="alert">Модуль отсутствует в черновике.</p>'); return; }
    setPane(`<div class="panel"><h2>${item ? 'Настройки модуля' : 'Новый модуль'}</h2><form>${field('title', 'Название модуля', item?.title, 'required')}
      <div class="course-actions">${submit(item ? 'Сохранить настройки' : 'Создать модуль')}${item ? button('Удалить из черновика', 'delete-module', item.id, 'btn-danger btn-sm') : ''}</div></form></div>`);
    saveForm(async values => {
      const update = item ? await Api.put(`${base()}/modules/${path(item.id)}`, expected(values))
        : await command(`${base()}/modules`, expected({ ...values, position: course.modules.length }));
      changed(update);
      location.href = page({ id: course.id });
    });
  }

  function lessonForm() {
    const module = course.modules.find(item => item.id === route.module && (!route.lesson || item.lessons.some(lesson => lesson.id === route.lesson)));
    if (!module) { setPane('<p role="alert">Урок или модуль отсутствует в черновике.</p>'); return; }
    const item = module.lessons.find(lesson => lesson.id === route.lesson);
    setPane(`<div class="panel"><h2>${item ? 'Настройки урока' : 'Новый урок'}</h2><form>
      ${field('title', 'Название урока', item?.title, 'required')}${area('objective', 'Цель урока', item?.objective)}
      ${field('durationMinutes', 'Примерное время, мин', item?.durationMinutes ?? 15, 'type="number" min="1" step="1" required')}
      <label class="field"><span>Разрешить гостям читать урок</span><input type="checkbox" name="preview" ${item?.preview ? 'checked' : ''}></label>
      <div class="course-actions">${submit(item ? 'Сохранить настройки' : 'Создать урок')}
        ${item ? link('Копировать урок', { id: course.id, lesson: item.id, module: module.id, view: 'clone-lesson' }) + button('Удалить из черновика', 'delete-lesson', item.id, 'btn-danger btn-sm') : ''}</div></form></div>`);
    saveForm(async values => {
      const data = { ...values, durationMinutes: Number(values.durationMinutes), preview: values.preview === 'on' };
      const update = item ? await Api.put(`${base()}/lessons/${path(item.id)}`, expected(data))
        : await command(`${base()}/lessons`, expected({ ...data, moduleId: module.id, position: module.lessons.length }));
      changed(update);
      location.href = page({ id: course.id });
    });
  }

  function cloneLesson() {
    const choices = course.modules.map(module => [module.id, module.title]);
    setPane(`<div class="panel"><h2>Копировать урок</h2><p>Блокам копии будут присвоены новые идентификаторы.</p>
      <form>${select('moduleId', 'Целевой модуль', choices, route.module)}
      ${select('activityMode', 'Задания в копии', [['copy', 'Скопировать задания'], ['reuse', 'Сохранить закреплённые редакции']], 'copy')}
      ${submit('Создать копию')}</form></div>`);
    saveForm(async ({ moduleId, activityMode }) => {
      const target = course.modules.find(item => item.id === moduleId);
      changed(await command(`${base()}/lessons/${path(route.lesson)}/clone`, expected({ moduleId, activityMode, position: target.lessons.length })));
      location.href = page({ id: course.id });
    });
  }

  function mediaField(name, label, id, accept) {
    const fileId = `file-${crypto.randomUUID()}`;
    return `<div class="field" data-media-field="${name}"><label for="${fileId}">${label}</label>
      <input id="${fileId}" data-media-input type="file" accept="${accept}">
      <div class="course-actions">${button('Загрузить', 'upload', name)}${button('Убрать файл из блока', 'clear-asset', name, 'btn-ghost btn-sm')}</div>
      <p class="course-asset-current muted">${id ? `<a href="${esc(asset(id))}" target="_blank" rel="noopener">Открыть загруженный файл</a>` : 'Файл не выбран.'}</p></div>`;
  }

  function blockFields(block) {
    const data = block.content;
    switch (block.type) {
      case 'quiz': return AdminLessonQuizzes.render(block);
      case 'lab.rest': return AdminLessonRest.render(block, restLibraryAvailable);
      case 'text': case 'callout': case 'table': case 'image': case 'video': return '<div class="lesson-rich-editor" data-rich-editor></div>';
      case 'material': return `${field('title', 'Название материала', data.title)}${field('httpsUrl', 'Внешняя ссылка HTTPS', data.httpsUrl, 'type="url"')}
        ${mediaField('assetId', 'Или прикрепите файл', data.assetId, '.pdf,.txt,.png,.jpg,.jpeg,.webp')}`;
      default: return '<p class="muted">Этот тип блока требует обновления редактора.</p>';
    }
  }

  function newBlock(type) {
    if (['quiz', 'lab.rest'].includes(type)) return { id: crypto.randomUUID(), type, section: 'lecture', required: false };
    const content = { text: { format: 'richtext', doc: { type: 'doc', content: [{ type: 'paragraph' }] } }, material: { title: '' } };
    return { id: crypto.randomUUID(), type, section: type === 'material' ? 'materials' : 'lecture', content: content[type] };
  }

  function documentForm(focusId) {
    const info = course.modules.flatMap(module => module.lessons).find(item => item.id === route.lesson);
    const blocks = documentDraft.blocks;
    document.body.classList.add('is-lesson-editor');
    const add = index => `<div class="lesson-insert" aria-label="Добавить в урок"><span>Добавить</span>
      ${[['text', 'Текст', 'FileText'], ['material', 'Материал', 'Paperclip'], ['quiz', 'Тест', 'CircleHelp'], ['lab.rest', 'REST', 'Braces']].map(([kind, text, icon]) =>
        button(`${glyph(icon)}<span>${text}</span>`, 'insert', `${kind}:${index}`, 'btn-ghost btn-sm')).join('')}
      <span class="lesson-sql-soon" title="SQL-практика пока не подключена к серверу">SQL <small>Скоро</small></span></div>`;
    const blockControl = (label, action, id, icon) => button(`${glyph(icon)}<span>${label}</span>`, action, id, 'btn-ghost btn-sm');
    setPane(`<header class="lesson-editor-head">
      <div class="lesson-editor-heading"><a class="lesson-back" href="${esc(page({ id: course.id }))}">${glyph('ArrowLeft')} К программе курса</a>
      <p class="lesson-eyebrow">РЕДАКТОР УРОКА <span>· Черновик</span></p><h1>${esc(info?.title || 'Документ урока')}</h1>
      <p class="muted">${esc(info?.durationMinutes || 15)} мин · ${blocks.length} ${new Intl.PluralRules('ru').select(blocks.length) === 'one' ? 'блок' : new Intl.PluralRules('ru').select(blocks.length) === 'few' ? 'блока' : 'блоков'}</p></div>
      <div class="lesson-save-actions"><span data-save-state></span><div class="course-actions">
        ${button(`${glyph('Eye')}<span>${draftPreview ? 'К редактированию' : 'Предпросмотр'}</span>`, 'preview-draft')}
        ${button(`${glyph('Save')}<span>Сохранить урок</span>`, 'save-document', '', 'btn-primary')}
      </div></div>
    </header>
    <div class="lesson-editor-workspace">
      <nav class="lesson-outline" aria-label="Содержание урока"><span class="lesson-eyebrow">СОДЕРЖАНИЕ</span>
        ${blocks.length ? blocks.map((block, index) => `<button type="button" data-action="focus-block" data-value="${esc(block.id)}"><span>${String(index + 1).padStart(2, '0')}</span><span data-outline-title="${esc(block.id)}">${esc(outlineTitle(block))}</span></button>`).join('') : '<p class="muted">Здесь появятся блоки урока</p>'}
        <div class="lesson-outline-tools">${button('Импортировать Markdown', 'import-markdown', '', 'btn-ghost btn-sm')}${button('Закрытые ответы', 'import-answers', '', 'btn-ghost btn-sm')}${button('Отменить правки', 'reload', '', 'btn-ghost btn-sm')}</div>
      </nav>
      <div class="lesson-canvas">${draftPreview ? '<div class="lesson-draft-preview"><p class="lesson-preview-note">Предпросмотр текущих правок · вид ученика</p><div data-draft-preview></div></div>' : `
        ${!blocks.length ? `<div class="lesson-empty">${glyph('FileText')}<h2>Здесь начинается ваш урок</h2><p>Добавьте текст. В нём уже есть таблицы, изображения, видео и акценты.</p></div>` : ''}
        ${add(0)}${blocks.map((block, index) => `<section id="editor-block-${esc(block.id)}" class="lesson-editor-block" data-block="${esc(block.id)}" data-drop-block="${esc(block.id)}">
          <header class="lesson-block-head"><h2 tabindex="-1"><span class="lesson-block-number" draggable="true" data-drag-block="${esc(block.id)}">${String(index + 1).padStart(2, '0')}</span>${esc(typeLabel(block))}</h2>
            <div class="lesson-block-tools"><span class="lesson-section-label">${esc(views[block.section])}</span><details class="lesson-block-menu"><summary aria-label="Действия с блоком" title="Действия с блоком">${glyph('MoreHorizontal')}</summary><div>
              ${index > 0 ? blockControl('Выше', 'block-up', block.id, 'ChevronUp') : ''}${index + 1 < blocks.length ? blockControl('Ниже', 'block-down', block.id, 'ChevronDown') : ''}
              ${blockControl('Дублировать', 'duplicate-block', block.id, 'Copy')}${blockControl('Удалить', 'delete-block', block.id, 'Trash2')}
            </div></details></div>
          </header>
          ${blockFields(block)}
          <details class="lesson-block-settings"><summary>${glyph('Settings2')} Размещение блока</summary>
            ${select('section', 'Раздел урока', [['lecture', views.lecture], block.type === 'quiz' ? ['tests', views.tests] : block.type === 'lab.rest' ? ['practice', views.practice] : ['materials', views.materials]], block.section)}
          </details>
        </section>${add(index + 1)}`).join('')}`}
      </div>
    </div>`);
    updateSaveState();
    if (draftPreview) {
      const preview = pane.querySelector('[data-draft-preview]');
      const groups = Object.entries(views).filter(([section]) => blocks.some(block => block.section === section));
      preview.innerHTML = groups.map(([section, label]) => `<section class="lesson-preview-section"><h2>${esc(label)}</h2><div data-preview-section="${section}"></div></section>`).join('') || '<p class="muted">Добавьте первый блок, чтобы увидеть урок.</p>';
      for (const [section] of groups) renderDocument(preview.querySelector(`[data-preview-section="${section}"]`), documentDraft, section, () => '#', block =>
        ['quiz', 'lab.rest'].includes(block.type) ? `<div class="course-callout"><strong>${esc(typeLabel(block))}</strong><p>${block.activityRevisionId ? 'Задание добавлено. Интерактивная проверка доступна в предпросмотре сохранённой версии.' : 'Сначала закрепите редакцию задания.'}</p></div>` : null);
      preview.insertAdjacentHTML('beforeend', `<div class="course-actions mt-16">${button('Открыть интерактивный предпросмотр сохранённой версии', 'preview')}</div>`);
      return;
    }
    for (const panel of pane.querySelectorAll('[data-block]')) {
      const block = blocks.find(item => item.id === panel.dataset.block);
      if (block.type === 'lab.rest') AdminLessonRest.bind(block, panel, markDirty);
      if (visualTypes.has(block.type)) richEditors.set(block.id, LessonEditor.mount(panel.querySelector('[data-rich-editor]'), block, {
        changed: () => {
          markDirty();
          const title = pane.querySelector(`[data-outline-title="${block.id}"]`);
          if (title) title.textContent = outlineTitle(block);
        }, message: (text, isError = false) => show(text, [], isError), upload: uploadFile
      }));
    }
    if (focusId) focusBlock(focusId);
  }

  function outlineTitle(block) {
    if (!visualTypes.has(block.type)) return block.content?.title || typeLabel(block);
    if (block.content?.format === 'richtext') {
      const text = node => node.text || (node.content || []).map(text).join(' ');
      return text(block.content.doc.content?.find(node => ['heading', 'paragraph'].includes(node.type)) || {}).trim().slice(0, 65) || 'Текст';
    }
    return (block.content?.source?.split('\n').find(line => line.trim())?.replace(/^#+\s*/, '') || block.content?.caption || typeLabel(block)).slice(0, 65);
  }

  function focusBlock(id) {
    const target = document.getElementById('editor-block-' + id);
    target?.scrollIntoView({ block: 'start', behavior: 'smooth' });
    if (richEditors.has(id)) richEditors.get(id).focus();
    else target?.querySelector('h2').focus({ preventScroll: true });
  }

  function syncRichEditors() {
    const previous = JSON.stringify(documentDraft);
    for (const instance of richEditors.values()) instance.sync();
    if (JSON.stringify(documentDraft) !== previous) markDirty();
  }

  function practiceData(id) {
    const src = 'admin-fixtures.html?' + query({ new: 'rest', embedded: '1', returnTo: page({ id: course.id, lesson: route.lesson }) });
    const modal = AppUI.modal({ title: 'Данные для практики', wide: true,
      html: `<iframe class="practice-data-frame" title="Создание данных для REST-задания" src="${esc(src)}"></iframe>`,
      beforeClose: () => stopped || (frame.contentWindow.PracticeData?.canClose() ?? true),
      onClose: () => {
        window.removeEventListener('message', receive);
        if (!stopped) guarded(async () => {
          await AdminLessonRest.loadLibrary(); restLibraryAvailable = true; documentForm(id); show('Список данных для практики обновлён.');
        }, 'Обновление данных для практики…');
      }
    });
    authorDialog = modal;
    const frame = modal.body.querySelector('iframe');
    const receive = async event => {
      if (event.origin !== location.origin || event.source !== frame.contentWindow || event.data?.type !== 'ag:practice-data-close') return;
      modal.close();
    };
    window.addEventListener('message', receive);
  }

  function openMarkdownImport() {
    if (dirty) { show('Сохраните документ перед импортом.', [], true); return; }
    const parts = [
      ['lectureMarkdown', 'Лекция'], ['exercisesMarkdown', 'Упражнения'], ['answersMarkdown', 'Закрытые ответы']
    ];
    const modal = AppUI.modal({ title: 'Импортировать Markdown', wide: true, html: `<form>
      <p>Лекция и упражнения добавятся в конец документа. Ответы заменят закрытую заметку урока, если вы заполните это поле.</p>
      ${parts.map(([name, label]) => `<fieldset class="course-editor-card"><legend>${label}</legend>
        ${field(`${name}File`, 'Файл Markdown (UTF-8)', '', 'type="file" accept=".md,.markdown,text/markdown"')}
        ${area(name, 'Или вставьте Markdown')}</fieldset>`).join('')}
      <div class="course-actions mt-16">${submit('Добавить в черновик')}</div><p role="status" data-import-note></p></form>` });
    authorDialog = modal;
    const form = modal.body.querySelector('form');
    const notice = form.querySelector('[data-import-note]');
    const trigger = form.querySelector('[type=submit]');
    const sources = form.querySelectorAll('input,textarea');
    let imported = false, uncertain;
    form.addEventListener('submit', async event => {
      event.preventDefault();
      if (trigger.disabled || stopped) return;
      trigger.disabled = true;
      try {
        if (!imported) {
          const body = uncertain || expected({});
          if (!uncertain) {
            for (const [name] of parts) {
              const upload = form.elements[`${name}File`].files[0];
              const text = upload ? await markdownFile(upload) : form.elements[name].value;
              if (text.trim()) body[name] = text;
            }
          }
          if (Object.keys(body).length === 1) { notice.textContent = 'Добавьте хотя бы один текст.'; return; }
          if (stopped) return;
          notice.textContent = 'Импорт в черновик…';
          uncertain = body;
          await command(lessonImport(), body);
          imported = true;
          trigger.textContent = 'Обновить документ';
        }
        const latest = await Api.get(lessonDocument());
        if (stopped) return;
        documentDraft = latest.document;
        modal.close();
        changed({ ...course, version: latest.version }, documentForm);
        pane.querySelector('[data-action=import-markdown]').focus();
      } catch (error) {
        if (!imported && error.status && error.status < 500 && ![408, 429].includes(error.status)) uncertain = null;
        for (const source of sources) source.disabled = Boolean(uncertain);
        trigger.textContent = imported ? 'Обновить документ' : uncertain ? 'Повторить отправку' : 'Добавить в черновик';
        notice.textContent = imported ? 'Импорт сохранён. Повторите загрузку документа.' : errorText(error);
        notice.insertAdjacentHTML('beforeend', fieldErrors(error.body?.error?.fieldErrors));
      } finally { trigger.disabled = false; }
    });
    form.elements.lectureMarkdown.focus();
  }

  async function markdownFile(file) {
    const content = await file.arrayBuffer();
    try { return new TextDecoder('utf-8', { fatal: true }).decode(content); }
    catch (error) { throw { editorMessage: 'Файл должен быть сохранён в UTF-8.' }; }
  }

  async function openImportedAnswers() {
    const { markdown } = await Api.get(`${lessonImport()}/answers`);
    if (stopped) return;
    authorDialog = AppUI.modal({ title: 'Закрытые ответы', wide: true,
      html: markdown ? area('privateAnswers', 'Ответы автора', markdown, 'readonly') : '<p>Ответы для этого урока ещё не импортировались.</p>' });
    status.replaceChildren();
  }

  function publishForm() {
    setPane(`<div class="panel"><h2>Публикация</h2><p>Перед публикацией курс проверяется сам: программа, файлы и решения тренажёров. Если что-то не так, релиз не выйдет, а здесь появится список правок.</p>
      <p class="muted">Черновик · версия ${esc(course.version)}</p><div class="course-actions">${button('Опубликовать', 'publish', '', 'btn-primary')}
      ${button('Только проверить', 'preflight', '', 'btn-outline')}
      ${course.currentReleaseId && !course.archived ? `<a class="btn btn-outline" href="${esc(CourseLessons.url(course.id))}">Открыть курс</a>
      ${button('Снять курс с витрины', 'archive-course')}` : ''}</div></div>
      <div class="panel course-editor-section"><h3>Релизы</h3>
      ${releases.length ? releases.map(release => `<details class="course-editor-card"><summary>Релиз ${esc(release.number)} · ${release.available ? 'Доступен' : 'Отозван'}</summary>
        <p>${esc(new Date(release.publishedAt).toLocaleString('ru-RU'))}</p>
        ${release.available ? button('Отозвать релиз', 'withdraw-release', release.id, 'btn-danger btn-sm') : `<p>${esc(release.withdrawalReason || '')}</p>`}
        ${release.available ? release.manifest.lessons.flatMap(item => item.document.blocks.filter(block => block.required).map(block => `
          <div class="course-actions"><span>${esc(item.lesson.title)}</span>${button('Исключить обязательный блок ' + esc(block.id.slice(0, 8)), 'waive-block', release.id + '/' + block.id)}</div>`)).join('') : ''}
      </details>`).join('') : '<p class="muted">Опубликованных релизов пока нет.</p>'}</div>`);
  }

  async function loadPublish() {
    releases = await Api.get(`${base()}/releases`);
    publishForm();
  }

  function withReason(title, write) {
    const modal = AppUI.modal({ title, html: `<form>${area('reason', 'Причина', '', 'required maxlength="2000"')}${submit('Подтвердить')}</form>` });
    modal.body.querySelector('form').addEventListener('submit', async event => {
      event.preventDefault();
      try {
        await write(new FormData(event.currentTarget).get('reason'));
        modal.close();
      } catch (error) {
        let status = modal.body.querySelector('[role=alert]');
        if (!status) {
          status = document.createElement('p');
          status.setAttribute('role', 'alert');
          modal.body.append(status);
        }
        status.textContent = errorText(error);
      }
    });
  }

  async function requestPreflight() {
    preflight = await command(`${base()}/preflights`, expected({}));
    const id = preflight.id ?? preflight.preflightId;
    const statusPath = `${base()}/preflights/${path(id)}`;
    for (let attempt = 0; attempt < 30 && ['queued', 'running'].includes(preflight.status) && !stopped; attempt++) {
      await new Promise(resolve => setTimeout(resolve, 1000));
      preflight = await Api.get(statusPath);
    }
  }

  const lessonOf = id => course.modules.flatMap(module => module.lessons).find(lesson => lesson.id === id);
  const activityPath = /^lessons\.([^.]+)\.document\.blocks\[(\d+)\]\.activityRevisionId$/;

  // Непроверенные тренажёры прогоняем сами: автору не нужно открывать предпросмотр каждого урока.
  async function rehearseTrainers(errors) {
    const targets = [];
    const snapshots = new Map();
    for (const error of errors) {
      const [, lesson, index] = activityPath.exec(error.path) || [];
      if (!lesson) continue;
      if (!snapshots.has(lesson)) {
        const { id } = await command('/api/admin/previews', expected({ courseId: course.id, lessonId: lesson }));
        snapshots.set(lesson, { id, document: (await Api.get('/api/admin/previews/' + path(id))).document });
      }
      const { id, document } = snapshots.get(lesson);
      const block = document.blocks[Number(index)];
      if (block?.type === 'lab.rest') targets.push({ error, preview: id, block });
    }
    const failures = new Map();
    for (const [index, { error, preview, block }] of targets.entries()) {
      if (stopped) break;
      show(`Проверяем решения тренажёров: ${index + 1} из ${targets.length}…`);
      try {
        const { outcome, message } = await CourseRest.rehearse(preview, block.id, () => !stopped);
        if (outcome === 'incorrect') failures.set(error.path, `Решение автора не прошло проверку тренажёра${message ? `: ${message}` : ''}`);
        else if (outcome !== 'passed') failures.set(error.path, 'Тренажёр не ответил. Повторите проверку');
      } catch (cause) { failures.set(error.path, errorText(cause)); }
    }
    return { count: targets.length, failures };
  }

  function preflightProblems(errors) {
    return `<ul class="course-field-errors">${errors.map(({ path: place, message }) => {
      const [, lessonId, index] = /^lessons\.([^.]+)\.document(?:\.blocks\[(\d+)\])?/.exec(place) || [];
      const lesson = lessonId && lessonOf(lessonId);
      const module = course.modules.find(item => place.startsWith(`modules.${item.id}.`));
      const where = lesson ? `<a href="${esc(page({ id: course.id, lesson: lesson.id }))}">Урок «${esc(lesson.title)}»${index ? `, блок ${Number(index) + 1}` : ''}</a>: `
        : module ? `Модуль «${esc(module.title)}»: ` : '';
      return `<li>${where}${esc(message)}</li>`;
    }).join('')}</ul>`;
  }

  function showPreflight() {
    publishForm();
    if (preflight.status === 'passed') show('Проверка пройдена. Курс можно опубликовать.');
    else if (preflight.status === 'failed') {
      show('Курс пока не готов к публикации. Исправьте:', [], true);
      status.insertAdjacentHTML('beforeend', preflightProblems(preflight.fieldErrors));
    } else {
      show('Проверка ещё выполняется. Повторите запрос статуса.');
      status.insertAdjacentHTML('beforeend', button('Запросить статус', 'preflight-status', preflight.id ?? preflight.preflightId));
    }
  }

  async function runPreflight() {
    await requestPreflight();
    if (preflight.status === 'failed') {
      const { count, failures } = await rehearseTrainers(preflight.fieldErrors);
      if (stopped) return;
      if (count) await requestPreflight();
      preflight.fieldErrors = (preflight.fieldErrors || []).map(error => ({ ...error, message: failures.get(error.path) || error.message }));
    }
    showPreflight();
  }

  async function preview() {
    const snapshot = await Api.get('/api/admin/previews/' + path(route.preview));
    const view = Object.hasOwn(views, route.view) ? route.view : 'lecture';
    const previewLink = active => page({ id: route.id, lesson: route.lesson, preview: route.preview, previewVersion: route.previewVersion, view: active });
    setPane(`<div class="panel"><h2>${esc(snapshot.title || 'Предпросмотр')}</h2>
      ${route.id && route.lesson && Api.user.role !== 'REVIEWER' ? link('Вернуться к документу', { id: route.id, lesson: route.lesson }) : ''}
      ${tabs(view, previewLink)}<div class="learn-body" data-preview-document></div></div>`);
    if (stopped) return;
    const previewDocument = pane.querySelector('[data-preview-document]');
    const editable = Api.user.role !== 'REVIEWER';
    renderDocument(previewDocument, snapshot.document, view, previewLink, block =>
      CourseQuizzes.widget(block, null, location.href, null, editable ? 'edit' : 'read') ??
      CourseRest.widget(block, null, location.href, { preview: route.preview, readOnly: !editable }));
    for (const anchor of previewDocument.querySelectorAll('[data-course-lesson-link]')) {
      const target = new URL(anchor.href).searchParams;
      if (target.get('id') !== route.id) continue;
      const lessonId = target.get('lesson');
      const tab = target.get('view');
      if (lessonId === route.lesson) {
        anchor.href = previewLink(tab);
      } else if (editable && /^\d+$/.test(route.previewVersion ?? '')) {
        // Переход использует ту же версию черновика. API отклонит запрос после правок.
        anchor.addEventListener('click', async event => {
          event.preventDefault();
          try {
            const next = await command('/api/admin/previews', { courseId: route.id, lessonId, expectedVersion: Number(route.previewVersion) });
            location.href = page({ id: route.id, lesson: lessonId, preview: next.id, previewVersion: route.previewVersion, view: tab });
          } catch (error) { show(errorText(error), null, true); }
        });
      }
    }
    for (const article of previewDocument.querySelectorAll('[data-quiz]')) {
      const block = snapshot.document.blocks.find(item => item.id === article.dataset.quiz);
      const endpoint = `/api/admin/previews/${path(route.preview)}/blocks/${path(block.id)}/checks`;
      CourseQuizzes.bindPreview(article, block, payload => command(endpoint, payload));
    }
    for (const article of previewDocument.querySelectorAll('[data-rest-preview]')) CourseRest.bindPreview(article, route.preview, () => !stopped);
  }

  function copyChanges() {
    const form = pane.querySelector('form');
    const restDrafts = documentDraft ? AdminLessonRest.backup(documentDraft.blocks) : [];
    const data = restDrafts.length ? { document: documentDraft, restDrafts } :
      documentDraft || (form ? Object.fromEntries(new FormData(form)) : ordered ? programPayload() : {});
    authorDialog = AppUI.modal({ title: 'Ваши несохранённые правки', html: area('copy', 'Скопируйте этот текст', JSON.stringify(data, null, 2)), wide: true });
    authorDialog.body.querySelector('textarea').select();
  }

  async function upload(target, name) {
    const file = target.closest('[data-media-field]').querySelector('[data-media-input]').files[0];
    if (!file) { show('Сначала выберите файл.', [], true); return; }
    await guarded(async () => {
      const result = await uploadFile(file);
      updateAsset(target, name, result.id);
      show('Файл загружен. Сохраните документ, чтобы добавить его к уроку.');
    }, 'Загрузка файла…');
  }

  async function uploadFile(file) {
    if (stopped) throw { editorMessage: 'Редактор закрыт.' };
    const form = new FormData();
    form.set('purpose', 'author_content');
    form.set('file', file);
    uploadsPending++;
    try {
      const result = await Api.post('/api/assets/uploads', form, { 'Idempotency-Key': crypto.randomUUID() });
      if (!result.id || result.state !== 'ready') throw { editorMessage: 'Файл не прошёл проверку.' };
      return result;
    } finally { uploadsPending--; }
  }

  function updateAsset(target, name, id) {
    const block = documentDraft.blocks.find(item => item.id === target.closest('[data-block]').dataset.block);
    if (id) block.content[name] = id;
    else delete block.content[name];
    target.closest('[data-media-field]').querySelector('.course-asset-current').innerHTML = id
      ? `<a href="${esc(asset(id))}" target="_blank" rel="noopener">Открыть загруженный файл</a>` : 'Файл не выбран.';
    markDirty();
  }

  async function removeItem(kind, id) {
    const module = kind === 'module' ? course.modules.find(item => item.id === id) : null;
    const accepted = await AppUI.confirm({ title: module ? 'Удалить модуль из черновика?' : 'Удалить урок из черновика?',
      text: module ? `Будут удалены уроки модуля: ${module.lessons.map(lesson => lesson.title).join(', ') || 'уроков нет'}.` : 'Урок исчезнет из следующей версии курса.',
      confirmText: 'Удалить из черновика', danger: true });
    if (!accepted) return;
    await guarded(async () => {
      await Api.delete(`${base()}/${kind === 'module' ? 'modules' : 'lessons'}/${path(id)}`,
        expected(module ? { lessonIds: module.lessons.map(lesson => lesson.id) } : {}));
      dirty = false;
      location.href = page({ id: course.id });
    });
  }

  const actions = {
    'focus-block': focusBlock,
    'preview-draft': () => { syncRichEditors(); draftPreview = !draftPreview; documentForm(); },
    'copy-changes': copyChanges,
    reload: async () => { if (await confirmDiscard()) { dirty = false; location.reload(); } },
    'cancel-order': async () => { if (await confirmDiscard()) { dirty = false; program(); status.replaceChildren(); } },
    'save-order': () => guarded(async () => changed(await Api.put(`${base()}/order`, expected({ modules: programPayload() })), program)),
    'delete-module': id => removeItem('module', id),
    'delete-lesson': id => removeItem('lesson', id),
    'import-markdown': openMarkdownImport,
    'import-answers': () => guarded(openImportedAnswers, 'Загрузка ответов…'),
    'save-document': () => guarded(async () => {
      if (uploadsPending) throw { editorMessage: 'Дождитесь завершения загрузки медиа.' };
      syncRichEditors();
      if (AdminLessonQuizzes.pending(documentDraft.blocks)) throw { editorMessage: 'Зафиксируйте редакцию изменённого теста перед сохранением документа.' };
      if (documentDraft.blocks.some(block => block.type === 'quiz' && !block.activityRevisionId)) throw { editorMessage: 'Выберите или зафиксируйте редакцию каждого теста.' };
      if (AdminLessonRest.pending(documentDraft.blocks)) throw { editorMessage: 'Зафиксируйте изменённое REST-задание или сохраните его настройки отдельно.' };
      if (documentDraft.blocks.some(block => block.type === 'lab.rest' && !block.activityRevisionId)) throw { editorMessage: 'Выберите или зафиксируйте редакцию каждого REST-задания.' };
      const saved = await Api.put(lessonDocument(), { expectedVersion: course.version, document: documentDraft });
      changed({ ...course, version: saved.version });
    }),
    insert: value => {
      const [type, index] = value.split(':');
      if (!['text', 'material', 'quiz', 'lab.rest'].includes(type)) return;
      const block = newBlock(type);
      documentDraft.blocks.splice(Number(index), 0, block);
      markDirty();
      documentForm(block.id);
    },
    'duplicate-block': async id => {
      if (!await AppUI.confirm({ title: 'Дублировать блок?', text: 'Копия получит собственный идентификатор.', confirmText: 'Дублировать' })) return;
      const index = documentDraft.blocks.findIndex(block => block.id === id);
      const block = { ...structuredClone(documentDraft.blocks[index]), id: crypto.randomUUID() };
      documentDraft.blocks.splice(index + 1, 0, block);
      markDirty();
      documentForm(block.id);
    },
    'delete-block': async id => {
      if (!await AppUI.confirm({ title: 'Удалить блок?', text: 'Блок будет удалён из черновика урока.', confirmText: 'Удалить блок', danger: true })) return;
      AdminLessonQuizzes.forget(id); AdminLessonRest.forget(id); documentDraft.blocks = documentDraft.blocks.filter(block => block.id !== id); markDirty(); documentForm();
    },
    quiz: (name, target) => guarded(async () => {
      const block = documentDraft.blocks.find(item => item.id === target.closest('[data-block]').dataset.block);
      const pinChanged = await AdminLessonQuizzes.edit(block, name, target, command);
      if (pinChanged === null) {
        if (name !== 'usages') documentForm(block.id);
        return;
      }
      markDirty();
      documentForm(block.id);
      show(pinChanged ? 'Редакция привязана. Сохраните документ.' : 'Изменения теста ещё не сохранены.');
    }, 'Обновление теста…'),
    rest: (name, target) => {
      if (name === 'data-library') { practiceData(target.closest('[data-block]').dataset.block); return; }
      return guarded(async () => {
      const block = documentDraft.blocks.find(item => item.id === target.closest('[data-block]').dataset.block);
      const message = await AdminLessonRest.edit(block, name, target, command);
      if (name === 'refresh-library') restLibraryAvailable = true;
      else if (!['edit-library', 'save-activity'].includes(name)) markDirty();
      documentForm(block.id);
      show(message);
      }, 'Проверка настроек REST…');
    },
    upload: (name, target) => upload(target, name),
    'clear-asset': (name, target) => updateAsset(target, name),
    preview: async () => {
      if (!await confirmDiscard()) return;
      await guarded(async () => {
        const result = await command('/api/admin/previews', expected({ courseId: course.id, lessonId: route.lesson }));
        dirty = false;
        location.href = page({ id: course.id, lesson: route.lesson, preview: result.id, previewVersion: course.version });
      }, 'Подготовка предпросмотра…');
    },
    preflight: () => guarded(runPreflight, 'Проверка черновика…'),
    'preflight-status': id => guarded(async () => {
      preflight = await Api.get(`${base()}/preflights/${path(id)}`);
      showPreflight();
    }, 'Проверка черновика…'),
    publish: () => guarded(async () => {
      if (preflight?.status !== 'passed') await runPreflight();
      if (stopped || preflight.status !== 'passed') return;
      show('Публикация…');
      const result = await command(`${base()}/releases`, { expectedDraftVersion: course.version, preflightId: preflight.id ?? preflight.preflightId });
      course.currentReleaseId = result.releaseId || result.id;
      preflight = null;
      await loadPublish();
      show('Релиз опубликован. Курс доступен в каталоге.');
    }, 'Проверка черновика…'),
    'archive-course': async () => {
      if (!await AppUI.confirm({ title: 'Снять курс с витрины?', text: 'Ученики с начатым прохождением сохранят доступ.' })) return;
      await guarded(async () => {
        course = await command(`${base()}/archive`, expected({}));
        preflight = null;
        await loadPublish();
        show('Курс снят с витрины.');
      });
    },
    'withdraw-release': id => withReason('Отозвать релиз', async reason => {
      await command(`/api/admin/releases/${path(id)}/withdraw`, { reason });
      await loadPublish();
      show('Релиз отозван.');
    }),
    'waive-block': ref => withReason('Снять обязательность блока', async reason => {
      const [id, placementId] = ref.split('/');
      await command(`/api/admin/releases/${path(id)}/waivers`, { placementId, reason });
      show('Блок исключён из обязательных.');
    })
  };

  for (const direction of ['up', 'down']) {
    const offset = direction === 'up' ? -1 : 1;
    actions['module-' + direction] = id => {
      const index = ordered.findIndex(module => module.id === id);
      move(ordered, index, index + offset); markDirty(); program(false);
    };
    actions['lesson-' + direction] = id => {
      const { module, position } = findLesson(id);
      move(module.lessons, position, position + offset); markDirty(); program(false);
    };
    actions['block-' + direction] = id => {
      const index = documentDraft.blocks.findIndex(block => block.id === id);
      move(documentDraft.blocks, index, index + offset); markDirty(); documentForm(id);
    };
  }

  function bindChanges() {
    editor.addEventListener('input', event => {
      const blockNode = event.target.closest('[data-block]');
      if (!blockNode) { if (event.target.form) markDirty(); return; }
      const block = documentDraft.blocks.find(item => item.id === blockNode.dataset.block);
      if (block.type === 'quiz' && AdminLessonQuizzes.input(block, event.target)) {
        markDirty();
        if (event.target.dataset.quizField === 'type') documentForm(block.id);
        return;
      }
      if (block.type === 'lab.rest' && AdminLessonRest.input(block, event.target)) { markDirty(); return; }
      const name = event.target.name;
      if (!name) return;
      const value = event.target.value;
      if (name === 'section') block.section = value;
      else if (name === 'required') block.required = event.target.checked;
      else if (['caption', 'httpsUrl'].includes(name) && !value.trim()) delete block.content[name];
      else block.content[name] = value;
      markDirty();
      if (name === 'section') blockNode.querySelector('.lesson-section-label').textContent = views[value];
    });
    editor.addEventListener('change', event => {
      const id = event.target.dataset.moveLesson;
      if (id) moveLesson(id, event.target.value);
    });
    document.addEventListener('click', async event => {
      const action = event.target.closest('[data-action]');
      if (action && editor.contains(action)) {
        if (uploadsPending) { show('Дождитесь завершения загрузки медиа.'); return; }
        if (!busy && actions[action.dataset.action]) await actions[action.dataset.action](action.dataset.value, action);
        return;
      }
      const anchor = event.target.closest('a[href]');
      if (!anchor || !dirty || event.defaultPrevented || anchor.target === '_blank' || event.ctrlKey || event.metaKey || event.shiftKey || event.altKey) return;
      event.preventDefault();
      if (await confirmDiscard()) { dirty = false; location.href = anchor.href; }
    });
    window.addEventListener('beforeunload', event => { if (dirty) { event.preventDefault(); event.returnValue = ''; } });
    document.addEventListener('keydown', event => {
      if ((event.ctrlKey || event.metaKey) && event.key.toLowerCase() === 's' && documentDraft) {
        event.preventDefault(); if (!busy) actions['save-document']();
      }
    });
  }

  function bindDrag() {
    let source;
    const handlers = {
      module: (id, target) => {
        move(ordered, ordered.findIndex(item => item.id === id), ordered.findIndex(item => item.id === target.dataset.dropModule));
        markDirty(); program(false);
      },
      lesson: (id, target) => {
        const targetId = target.dataset.dropLesson;
        moveLesson(id, targetId ? findLesson(targetId).module.id : target.dataset.dropModule, targetId);
      },
      block: (id, target) => {
        const blocks = documentDraft.blocks;
        move(blocks, blocks.findIndex(item => item.id === id), blocks.findIndex(item => item.id === target.dataset.dropBlock));
        markDirty(); documentForm(id);
      }
    };
    const targetFor = event => source && event.target.closest(`[data-drop-${source.kind}]${source.kind === 'lesson' ? ',[data-drop-module]' : ''}`);
    editor.addEventListener('dragstart', event => {
      const handle = event.target.closest('[draggable="true"]');
      const kind = handle && Object.keys(handlers).find(key => handle.hasAttribute(`data-drag-${key}`));
      if (!kind) return;
      source = { kind, id: handle.getAttribute(`data-drag-${kind}`) };
      event.dataTransfer.effectAllowed = 'move';
      event.dataTransfer.setData('text/plain', source.id);
    });
    editor.addEventListener('dragover', event => { if (targetFor(event)) event.preventDefault(); });
    editor.addEventListener('drop', event => {
      const target = targetFor(event);
      if (!target) return;
      event.preventDefault();
      handlers[source.kind](source.id, target);
      source = null;
    });
    editor.addEventListener('dragend', () => { source = null; });
  }

  async function load() {
    if (route.preview) { await preview(); return; }
    if (!route.id) { if (route.view === 'new') courseForm(); else await catalog(); return; }
    course = await Api.get(`${root}/${path(route.id)}/draft`);
    const routeHandlers = { settings: courseForm, clone: cloneCourse, module: moduleForm, lesson: lessonForm, 'clone-lesson': cloneLesson, publish: loadPublish };
    if (Object.hasOwn(routeHandlers, route.view)) { await routeHandlers[route.view](); return; }
    if (route.lesson) {
      const saved = await Api.get(lessonDocument());
      course.version = saved.version;
      documentDraft = saved.document;
      await Promise.all([
        AdminLessonQuizzes.loadLibrary().catch(() => {}),
        AdminLessonRest.loadLibrary().then(() => { restLibraryAvailable = true; }).catch(() => {})
      ]);
      documentForm();
    } else program();
  }

  document.addEventListener('DOMContentLoaded', async () => {
    await Api.ready;
    AppUI.mountHeader('admin');
    AppUI.mountFooter();
    editor = document.getElementById('courseEditor');
    if (!Api.user) {
      editor.innerHTML = `<div class="panel"><h2>Войдите в аккаунт сотрудника</h2><a class="btn btn-primary" href="${esc(loginUrl('admin-courses.html' + location.search))}">Войти</a></div>`;
      return;
    }
    if (!['METHODIST', 'SUPERADMIN'].includes(Api.user.role) && !(route.preview && Api.user.role === 'REVIEWER')) {
      editor.innerHTML = '<p role="alert">У аккаунта нет доступа к редакторской курсов.</p>';
      return;
    }
    editor.innerHTML = '<aside></aside><div class="course-editor-pane"><div class="course-editor-status" aria-live="polite"></div><div data-editor-pane></div></div>';
    pane = editor.querySelector('[data-editor-pane]');
    status = editor.querySelector('.course-editor-status');
    window.addEventListener('ag:before-account-change', () => { stopped = true; dirty = false; authorDialog?.close(); editor.replaceChildren(); });
    bindChanges();
    bindDrag();
    await guarded(async () => { await load(); status.replaceChildren(); }, 'Загрузка серверных данных…');
  });
})();
