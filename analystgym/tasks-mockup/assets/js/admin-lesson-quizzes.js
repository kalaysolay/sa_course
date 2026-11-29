/* Настройки учебного теста хранятся отдельно от документа урока. */
window.AdminLessonQuizzes = (function () {
  const { esc, path } = CourseLessons;
  const endpoint = '/api/admin/activities';
  const drafts = new Map();
  let library = [];
  const option = () => ({ id: crypto.randomUUID(), text: '' });
  const question = () => ({ id: crypto.randomUUID(), type: 'single', prompt: '', options: [option(), option()], correctOptionIds: [], explanation: '' });
  const create = () => ({ title: '', instructions: '', passingPercent: 70, questions: [question()] });

  function state(block) {
    if (!drafts.has(block.id)) drafts.set(block.id, { authorConfig: create(), showForm: !block.activityRevisionId });
    return drafts.get(block.id);
  }

  async function loadLibrary() {
    const response = await Api.get(endpoint + '?pageSize=100');
    library = (Array.isArray(response) ? response : response.items).filter(item => item.kind === 'quiz');
  }

  function render(block) {
    const draft = state(block);
    const config = draft.authorConfig;
    const pinned = block.activityRevisionId ? `<p class="muted">Размещение использует редакцию <code>${esc(block.activityRevisionId)}</code>.</p>` : '<p class="muted">Зафиксируйте или выберите редакцию, затем сохраните документ.</p>';
    const items = library.filter(item => item.revisionId);
    const rows = items.map(item => `<option value="${esc(item.id)}">${esc(item.title || 'Без названия')}</option>`).join('');
    const questions = config.questions.map((item, index) => `<fieldset class="course-editor-card" data-quiz-question="${esc(item.id)}">
      <legend>Вопрос ${index + 1}</legend>
      <label class="field">Вопрос<textarea data-quiz-field="prompt">${esc(item.prompt)}</textarea></label>
      <label class="field">Тип ответа<select data-quiz-field="type"><option value="single" ${item.type === 'single' ? 'selected' : ''}>Один вариант</option><option value="multiple" ${item.type === 'multiple' ? 'selected' : ''}>Несколько вариантов</option></select></label>
      ${item.options.map((answer, answerIndex) => `<div class="course-quiz-option" data-quiz-option="${esc(answer.id)}">
        <label class="field">Вариант ${answerIndex + 1}<input data-quiz-field="option" value="${esc(answer.text)}"></label>
        <label><input type="${item.type === 'single' ? 'radio' : 'checkbox'}" name="correct-${esc(block.id)}-${esc(item.id)}" data-quiz-field="correct" ${item.correctOptionIds.includes(answer.id) ? 'checked' : ''}> Правильный</label>
        ${item.options.length > 2 ? action('Удалить вариант', 'remove-option') : ''}</div>`).join('')}
      ${item.options.length < 10 ? action('Добавить вариант', 'add-option') : ''}
      <label class="field">Объяснение после проверки<textarea data-quiz-field="explanation">${esc(item.explanation)}</textarea></label>
      ${config.questions.length > 1 ? action('Удалить вопрос', 'remove-question') : ''}</fieldset>`).join('');
    return `<div data-quiz-admin>${pinned}<label class="field"><span>Обязательный блок</span><input type="checkbox" name="required" ${block.required ? 'checked' : ''}></label>
      ${rows ? `<label class="field">Тест из библиотеки<select data-quiz-library>${rows}</select></label><div class="course-actions">${action('Привязать редакцию', 'pin-library')}${action('Копировать тест', 'copy-library')}${action('Править тест', 'edit-library')}${action('Показать использования', 'usages')}</div>` : ''}
      ${draft.showForm ? `<div class="course-editor-section mt-16" data-quiz-config>
        <div class="course-actions">${draft.mode === 'json' ? action('Открыть форму', 'form-mode') : action('Открыть JSON', 'json-mode')}</div>
        ${draft.jsonText != null && draft.mode !== 'json' ? '<p class="muted">Сохранён неприменённый JSON.</p>' : ''}
        ${draft.mode === 'json' ? `<label class="field">Определение теста в JSON<textarea rows="14" spellcheck="false" data-quiz-field="json">${esc(draft.jsonText ?? JSON.stringify(config, null, 2))}</textarea></label>
          <div class="course-actions">${action('Применить JSON', 'apply-json')}${action('Сбросить JSON', 'reset-json')}</div>` : `
        <label class="field">Название теста<input data-quiz-field="title" value="${esc(config.title)}"></label>
        <label class="field">Инструкция<textarea data-quiz-field="instructions">${esc(config.instructions)}</textarea></label>
        <label class="field">Проходной порог, %<input type="number" min="1" max="100" data-quiz-field="passingPercent" value="${esc(config.passingPercent)}"></label>
        ${questions}<div class="course-actions mt-16">${config.questions.length < 30 ? action('Добавить вопрос', 'add-question') : ''}</div>`}
        <div class="course-actions">${action('Зафиксировать редакцию', 'revise', 'btn-primary')}</div>
      </div>` : action('Составить новый тест', 'new')}
      </div>`;
  }

  function action(label, name, style = 'btn-outline') {
    return `<button type="button" class="btn ${style} btn-sm" data-action="quiz" data-value="${name}">${label}</button>`;
  }

  function questionFor(block, target) {
    const id = target.closest('[data-quiz-question]')?.dataset.quizQuestion;
    return state(block).authorConfig.questions.find(item => item.id === id);
  }

  function input(block, target) {
    const name = target.dataset.quizField;
    if (!name) return false;
    const draft = state(block);
    if (name === 'json') {
      draft.jsonText = target.value;
      return true;
    }
    const item = questionFor(block, target);
    const answer = target.closest('[data-quiz-option]')?.dataset.quizOption;
    if (name === 'option') item.options.find(option => option.id === answer).text = target.value;
    else if (name === 'correct') {
      if (item.type === 'single') item.correctOptionIds = [answer];
      else if (target.checked) item.correctOptionIds = [...new Set([...item.correctOptionIds, answer])];
      else item.correctOptionIds = item.correctOptionIds.filter(id => id !== answer);
    } else if (name === 'type') {
      item.type = target.value;
      if (item.type === 'single') item.correctOptionIds = item.correctOptionIds.slice(0, 1);
    } else if (item) item[name] = target.value;
    else draft.authorConfig[name] = name === 'passingPercent' ? Number(target.value) : target.value;
    draft.unsaved = true;
    return true;
  }

  async function edit(block, name, target, command) {
    const draft = state(block);
    const item = questionFor(block, target);
    const config = draft.authorConfig;
    const choice = target.closest('[data-quiz-admin]').querySelector('[data-quiz-library]')?.value;
    const selected = library.find(activity => activity.id === choice);
    switch (name) {
      case 'usages': {
        const uses = await Api.get(`${endpoint}/${path(selected.id)}/usages`);
        AppUI.modal({ title: 'Где используется тест', html: uses.length ? `<ul>${uses.map(use =>
          `<li><a href="admin-courses.html?id=${path(use.courseId)}&amp;lesson=${path(use.lessonId)}">${esc(use.courseTitle)} · ${esc(use.lessonTitle)}</a><br><code>${esc(use.revisionId)}</code></li>`).join('')}</ul>`
          : '<p>В текущих черновиках размещений нет.</p>' });
        return null;
      }
      case 'json-mode': draft.mode = 'json'; return null;
      case 'form-mode': draft.mode = 'form'; return null;
      case 'reset-json': delete draft.jsonText; return null;
      case 'apply-json':
        applyJson(draft);
        return false;
      case 'add-question': config.questions.push(question()); break;
      case 'remove-question': config.questions = config.questions.filter(question => question !== item); break;
      case 'add-option': item.options.push(option()); break;
      case 'remove-option': {
        const answer = target.closest('[data-quiz-option]').dataset.quizOption;
        item.options = item.options.filter(option => option.id !== answer);
        item.correctOptionIds = item.correctOptionIds.filter(id => id !== answer);
        break;
      }
      case 'new': drafts.set(block.id, { authorConfig: create(), showForm: true }); return false;
      case 'pin-library':
        block.activityRevisionId = selected.revisionId;
        drafts.delete(block.id);
        return true;
      case 'copy-library': {
        const created = await command(endpoint, { kind: 'quiz', copy: true, sourceRevisionId: selected.revisionId });
        const current = await Api.get(`${endpoint}/${path(created.id)}/draft`);
        drafts.set(block.id, { ...current, showForm: true, saved: true });
        return false;
      }
      case 'edit-library': {
        const current = await Api.get(`${endpoint}/${path(selected.id)}/draft`);
        drafts.set(block.id, { ...current, showForm: true, saved: true });
        return false;
      }
      case 'revise': {
        if (draft.mode === 'json') applyJson(draft);
        else if (draft.jsonText != null) throw { editorMessage: 'Примените или сбросьте JSON перед сохранением.' };
        if (!draft.id) await command(endpoint, { kind: 'quiz', authorConfig: draft.authorConfig }).then(result => {
          draft.id = result.id;
          draft.version = result.version;
          draft.unsaved = false;
        });
        if (draft.unsaved) {
          const saved = await Api.put(`${endpoint}/${path(draft.id)}/draft`, { expectedVersion: draft.version, authorConfig: draft.authorConfig });
          draft.version = saved.version;
          draft.unsaved = false;
        }
        const rev = await command(`${endpoint}/${path(draft.id)}/revisions`, { expectedVersion: draft.version });
        block.activityRevisionId = rev.id;
        drafts.delete(block.id);
        return true;
      }
      default: return false;
    }
    draft.unsaved = true;
    return false;
  }

  function applyJson(draft) {
    if (draft.jsonText == null) return;
    let data;
    try { data = JSON.parse(draft.jsonText); }
    catch (_) { throw { editorMessage: 'Исправьте синтаксис JSON.' }; }
    if (!data || typeof data.title !== 'string' || !Array.isArray(data.questions)
      || data.questions.some(item => !item || !Array.isArray(item.options) || !Array.isArray(item.correctOptionIds)
        || item.options.some(option => !option || typeof option.text !== 'string'))) {
      throw { editorMessage: 'JSON должен содержать название, вопросы, варианты и список правильных ответов.' };
    }
    draft.authorConfig = data;
    draft.unsaved = true;
    delete draft.jsonText;
  }

  function pending(blocks) { return blocks.some(block => drafts.get(block.id)?.unsaved || drafts.get(block.id)?.jsonText != null); }
  function forget(id) { drafts.delete(id); }
  return { loadLibrary, render, input, edit, pending, forget };
})();
