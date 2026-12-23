/* Общие ссылки и представление опубликованного урока и редакционного превью. */
window.CourseLessons = (function () {
  const views = { lecture: 'Лекция', tests: 'Тесты', practice: 'Практика', materials: 'Материалы' };
  const types = {
    text: 'Текст', table: 'Таблица', image: 'Изображение', video: 'Видео', callout: 'Акцент',
    material: 'Материал', quiz: 'Тест', 'lab.rest': 'REST', 'lab.sql': 'SQL'
  };
  // Задания лежат в лекции отдельными карточками. Вид задаёт тип блока, поэтому новый тренажёр получает его сам.
  const icon = lines => `<svg viewBox="0 0 24 24" width="18" height="18" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">${lines}</svg>`;
  const activities = {
    quiz: { label: 'Проверьте себя', kind: 'Тест', icon: icon('<path d="M4 12.5l5 5L20 6.5"/>') },
    'lab.rest': { label: 'Попробуйте в тренажёре', kind: 'REST', icon: icon('<path d="M5 7l5 5-5 5M13 17h6"/>') },
    'lab.sql': { label: 'Попробуйте в тренажёре', kind: 'SQL', icon: icon('<ellipse cx="12" cy="6" rx="7" ry="3"/><path d="M5 6v12c0 1.7 3.1 3 7 3s7-1.3 7-3V6M5 12c0 1.7 3.1 3 7 3s7-1.3 7-3"/>') }
  };
  const activityHead = (type, status, attribute) => {
    const activity = activities[type];
    return `<header class="activity-head"><span class="activity-badge">${activity.icon}${activity.label}<span class="activity-kind">${activity.kind}</span></span>
      <span class="activity-progress" ${attribute}>${esc(status)}</span></header>`;
  };
  const esc = value => AppUI.esc(String(value ?? ''));
  const path = value => encodeURIComponent(value);
  const query = params => new URLSearchParams(Object.entries(params).filter(([, value]) => value != null)).toString();
  const url = (id, lesson, view, run) => 'course.html?' + query({ id, lesson, view: view === 'lecture' ? null : view, run });
  const loginUrl = next => 'login.html?' + query({ next });
  const asset = id => '/api/assets/' + path(id) + '/content';

  function demoMode() {
    return Api.mode === 'embedded' && new URLSearchParams(location.search).get('demo') === '1' &&
      (location.protocol === 'file:' || ['localhost', '127.0.0.1', '[::1]'].includes(location.hostname));
  }

  function errorText(error) {
    if (error.body?.error?.code === 'capability_unavailable') return 'Прохождение сейчас недоступно. Вернитесь позже.';
    if (error.status === 401) return 'Сессия завершилась. Войдите, чтобы продолжить.';
    if (error.status === 403) return 'У аккаунта нет доступа к этому действию.';
    if (error.status === 404) return 'Запись не найдена или недоступна.';
    if (error.status === 409) return 'Версия изменилась или операция уже выполнялась. Ваши поля остались в форме.';
    if (error.status === 410) return 'Эта версия больше недоступна.';
    if (error.status === 413) return 'Содержимое превышает допустимый размер.';
    if (error.body?.error?.code === 'workspaces_busy') return error.body.error.message;
    if (error.status === 429) return 'Слишком много запросов. Попробуйте позже.';
    return error.body?.error?.message || error.body?.message || error.editorMessage || 'Не удалось получить ответ сервера. Повторите попытку.';
  }

  function fieldErrors(errors) {
    if (!Array.isArray(errors) || errors.length === 0) return '';
    return '<ul class="course-field-errors">' + errors.map(item => `<li><code>${esc(item.path)}</code> ${esc(item.message)}</li>`).join('') + '</ul>';
  }

  function blockTitle(block) {
    return block.quiz?.title || block.rest?.title || block.activity?.title || block.content?.title || types[block.type] || 'Блок урока';
  }

  function blockBody(block) {
    const content = block.content || {};
    const caption = content.caption ? `<figcaption>${esc(content.caption)}</figcaption>` : '';
    switch (block.type) {
      case 'text':
        return `<div class="lesson-prose lesson-rich-content">${LessonRichContent.render(content)}</div>`;
      case 'callout':
        return `<aside class="course-callout">${AppMD.renderRestricted(content.text)}</aside>`;
      case 'table': {
        const tableCaption = content.caption ? `<caption>${esc(content.caption)}</caption>` : '';
        const heading = (content.columns || []).map(value => `<th scope="col">${esc(value)}</th>`).join('');
        const rows = (content.rows || []).map(row => `<tr>${row.map(value => `<td>${esc(value)}</td>`).join('')}</tr>`).join('');
        return `<div class="lesson-table-scroll" tabindex="0" role="region" aria-label="${esc(content.caption || 'Таблица')}"><table>${tableCaption}<thead><tr>${heading}</tr></thead><tbody>${rows}</tbody></table></div>`;
      }
      case 'image':
        return LessonRichContent.zoomableImage(content);
      case 'video': {
        const poster = content.posterAssetId ? ` poster="${esc(asset(content.posterAssetId))}"` : '';
        const captions = content.captionsAssetId ? `<track kind="captions" src="${esc(asset(content.captionsAssetId))}" srclang="ru" label="Русские">` : '';
        return `<figure class="course-media"><video data-lesson-media controls playsinline preload="metadata" aria-label="${esc(content.caption || 'Видео урока')}" src="${esc(asset(content.assetId))}"${poster}>${captions}</video>${caption}${mediaFailure('видео')}
          ${content.transcript ? `<details><summary>Расшифровка</summary>${AppMD.renderRestricted(content.transcript)}</details>` : ''}</figure>`;
      }
      case 'material': {
        const href = content.assetId ? asset(content.assetId) : AppMD.safeHttps(content.httpsUrl);
        return href ? `<a href="${esc(href)}" target="_blank" rel="noopener noreferrer">${esc(blockTitle(block))}</a>` : '<p role="status">Ссылка на материал недоступна.</p>';
      }
      default:
        return '<p role="status">Этот блок недоступен. Обновите страницу или обратитесь к автору курса.</p>';
    }
  }

  function mediaFailure(label) {
    return `<div class="course-media-error" hidden><p role="status">Не удалось загрузить ${label}.</p><button type="button" class="btn btn-outline btn-sm" data-media-retry>Повторить загрузку</button></div>`;
  }

  function bindMedia(host) {
    for (const media of host.querySelectorAll('[data-lesson-media]')) {
      const container = media.closest('figure');
      const failure = container.querySelector('.course-media-error');
      const control = media.closest('[data-image-zoom]') || media;
      const showFailure = () => { failure.hidden = false; control.hidden = true; };
      media.addEventListener('error', showFailure);
      if (media.error || (media.tagName === 'IMG' && media.complete && media.naturalWidth === 0)) showFailure();
      failure.querySelector('button').onclick = () => {
        control.hidden = false;
        failure.hidden = true;
        const source = new URL(media.src);
        source.searchParams.set('retry', Date.now());
        media.src = source.href;
        if (media.tagName === 'VIDEO') media.load();
      };
      if (control !== media) control.onclick = () => {
        const modal = AppUI.modal({ title: media.alt, html: `<img class="course-image-full" src="${esc(media.src)}" alt="${esc(media.alt)}">`, wide: true });
        if (container.classList.contains('course-diagram')) modal.root.classList.add('course-diagram-backdrop');
        modal.root.querySelector('[data-role="close"]').focus();
      };
    }
  }

  function renderDocument(host, document, view, link, activityRenderer) {
    if (document?.schemaVersion !== 1 || !Array.isArray(document.blocks)) {
      host.innerHTML = '<p role="alert">Формат урока изменился. Обновите страницу.</p>';
      return;
    }
    const selected = document.blocks.filter(block => {
      if (view === 'tests') return block.type === 'quiz';
      if (view === 'practice') return block.section === 'practice' || block.type.startsWith('lab.');
      return block.section === view;
    });
    const empty = { lecture: 'В лекции пока нет блоков.', tests: 'В уроке нет тестов.', practice: 'В уроке нет практики.', materials: 'К уроку не добавлены материалы.' };
    host.innerHTML = selected.length ? selected.map(block => {
      const inline = block.section === 'lecture' && view !== 'lecture';
      const body = inline ? `<p>${esc(blockTitle(block))} · <a href="${esc(link('lecture') + '#placement-' + path(block.id))}">Открыть в лекции</a></p>`
        : (activityRenderer?.(block) ?? blockBody(block));
      return `<section class="lesson-placement" id="placement-${esc(path(block.id))}" tabindex="-1">${body}</section>`;
    }).join('') : `<p class="muted">${empty[view]}</p>`;
    bindMedia(host);
    const placement = location.hash.slice(1);
    if (placement.startsWith('placement-')) {
      const target = documentElementById(placement);
      if (target && host.contains(target)) { target.focus({ preventScroll: true }); target.scrollIntoView({ block: 'start' }); }
    }
  }

  const documentElementById = id => window.document.getElementById(id);

  function tabs(active, link) {
    return `<nav class="course-views" aria-label="Разделы урока">${Object.entries(views).map(([id, text]) =>
      `<a class="btn ${id === active ? 'btn-primary' : 'btn-ghost'} btn-sm" href="${esc(link(id))}"${id === active ? ' aria-current="page"' : ''}>${text}</a>`).join('')}</nav>`;
  }

  return { views, types, activityHead, esc, path, query, url, loginUrl, asset, demoMode, errorText, fieldErrors, renderDocument, tabs };
})();
