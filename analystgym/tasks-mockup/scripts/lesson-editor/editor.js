import { Editor, Node } from '@tiptap/core';
import StarterKit from '@tiptap/starter-kit';
import { TableKit } from '@tiptap/extension-table';
import Placeholder from '@tiptap/extension-placeholder';
import { createElement, Bold, Italic, Underline, List, ListOrdered, Link, Image, Video, Table,
  Undo2, Redo2, MessageSquare, Code2, Trash2, Copy, ChevronUp, ChevronDown, Plus, Settings2,
  FileText, Paperclip, CircleHelp, Braces, ArrowLeft, Eye, Save, MoreHorizontal, X } from 'lucide';

const icons = { Bold, Italic, Underline, List, ListOrdered, Link, Image, Video, Table, Undo2, Redo2,
  MessageSquare, Code2, Trash2, Copy, ChevronUp, ChevronDown, Plus, Settings2, FileText, Paperclip,
  CircleHelp, Braces, ArrowLeft, Eye, Save, MoreHorizontal, X };
export const icon = name => icons[name] ? createElement(icons[name], { width: 18, height: 18, 'aria-hidden': 'true' }).outerHTML : '';
const esc = value => window.AppMD.esc(value ?? '');
const button = (label, command, glyph) => `<button type="button" class="rich-tool" data-rich-command="${command}" title="${label}" aria-label="${label}">${icon(glyph)}</button>`;

const Callout = Node.create({
  name: 'callout', group: 'block', content: 'block+', defining: true,
  addAttributes() { return { style: { default: 'note', parseHTML: element => element.getAttribute('data-callout-style') || 'note' } }; },
  parseHTML() { return [{ tag: 'aside[data-callout-style]' }]; },
  renderHTML({ node }) { return ['aside', { class: 'course-callout', 'data-callout-style': node.attrs.style }, 0]; }
});

function mediaNode(name, tag) {
  return Node.create({
    name, group: 'block', atom: true, draggable: true,
    addAttributes() {
      const keys = ['assetId', 'alt', 'caption', 'transcript', 'posterAssetId', 'captionsAssetId'];
      if (tag === 'img') keys.push('presentation');
      return Object.fromEntries(keys.map(key => [key, {
        default: null, parseHTML: element => element.getAttribute('data-' + key.toLowerCase())
      }]));
    },
    parseHTML() { return [{ tag: `figure[data-lesson-media="${name}"]` }]; },
    renderHTML({ node }) {
      const attrs = node.attrs;
      const data = { 'data-lesson-media': name, class: 'course-media', contenteditable: 'false',
        ...Object.fromEntries(Object.entries(attrs).filter(([, value]) => value != null).map(([key, value]) => ['data-' + key.toLowerCase(), value])) };
      const src = window.LessonRichContent.assetId(attrs.assetId) ? '/api/assets/' + attrs.assetId + '/content' : '';
      const media = tag === 'img' ? ['img', { src, alt: attrs.alt || '' }] : ['video', { src, controls: 'controls', preload: 'metadata', playsinline: 'playsinline',
        ...(attrs.posterAssetId ? { poster: '/api/assets/' + attrs.posterAssetId + '/content' } : {}) }];
      return ['figure', data, media, ...(attrs.caption ? [['figcaption', {}, attrs.caption]] : [])];
    }
  });
}

export function mount(host, block, { changed, message, upload }) {
  host.innerHTML = `<div class="rich-toolbar" role="toolbar" aria-label="Форматирование текста">
    <label class="rich-style"><span class="sr-only">Стиль текста</span><select data-rich-style aria-label="Стиль текста"><option value="paragraph">Обычный текст</option><option value="2">Заголовок 1</option><option value="3">Заголовок 2</option><option value="4">Заголовок 3</option></select></label>
    <span class="rich-tool-group">${button('Жирный (Ctrl+B)', 'bold', 'Bold')}${button('Курсив (Ctrl+I)', 'italic', 'Italic')}${button('Подчёркнутый (Ctrl+U)', 'underline', 'Underline')}</span>
    <span class="rich-tool-group">${button('Маркированный список', 'bulletList', 'List')}${button('Нумерованный список', 'orderedList', 'ListOrdered')}${button('Ссылка', 'link', 'Link')}</span>
    <span class="rich-tool-group">${button('Вставить таблицу', 'table', 'Table')}${button('Вставить изображение', 'image', 'Image')}${button('Вставить видео', 'video', 'Video')}${button('Акцент', 'callout', 'MessageSquare')}${button('Блок кода', 'codeBlock', 'Code2')}</span>
    <span class="rich-tool-group rich-history">${button('Отменить (Ctrl+Z)', 'undo', 'Undo2')}${button('Повторить (Ctrl+Shift+Z)', 'redo', 'Redo2')}</span>
  </div>
  <div class="rich-context" data-rich-table hidden role="toolbar" aria-label="Управление таблицей">
    <span>Таблица</span>${['addRowAfter|Добавить строку', 'addColumnAfter|Добавить столбец', 'deleteRow|Удалить строку', 'deleteColumn|Удалить столбец', 'deleteTable|Удалить таблицу'].map(value => {
      const [command, text] = value.split('|'); return `<button type="button" data-rich-table-command="${command}">${text}</button>`;
    }).join('')}
  </div>
  <div class="rich-context" data-rich-media hidden><span>Медиа</span><button type="button" data-rich-edit-media>Описание и подпись</button><button type="button" data-rich-remove-media>Удалить</button></div>
  <div class="rich-surface" data-rich-surface></div><div class="rich-footer"><span>Вставляйте текст, изображения и таблицы прямо в урок</span><span data-rich-count></span></div>`;
  const surface = host.querySelector('[data-rich-surface]');
  let editor;
  const options = { element: surface, extensions: [
    StarterKit.configure({ heading: { levels: [2, 3, 4] }, link: { openOnClick: false, protocols: ['https'],
      isAllowedUri: url => !!window.AppMD.safeHttps(url), HTMLAttributes: { rel: 'noopener noreferrer', target: '_blank' } } }),
    TableKit.configure({ table: { resizable: false } }),
    Placeholder.configure({ placeholder: 'Начните писать урок…' }), Callout, mediaNode('mediaImage', 'img'), mediaNode('mediaVideo', 'video')
  ], content: window.LessonRichContent.legacy(block),
  editorProps: {
    attributes: { class: 'lesson-prose', role: 'textbox', 'aria-label': 'Текст урока', 'aria-multiline': 'true', spellcheck: 'true' },
    handlePaste(view, event) {
      const files = [...(event.clipboardData?.files || [])].filter(file => /^(image|video)\//.test(file.type));
      if (!files.length) return false;
      event.preventDefault(); insertFiles(files); return true;
    },
    handleDrop(view, event, slice, moved) {
      if (moved || !event.dataTransfer?.files?.length) return false;
      const files = [...event.dataTransfer.files].filter(file => /^(image|video)\//.test(file.type));
      if (!files.length) return false;
      event.preventDefault();
      const position = view.posAtCoords({ left: event.clientX, top: event.clientY });
      if (position) editor.commands.setTextSelection(position.pos);
      insertFiles(files); return true;
    }
  },
  onUpdate: () => { sync(); changed(); refresh(); },
  onSelectionUpdate: () => refresh()
  };
  editor = new Editor(options);

  function sync() {
    block.type = 'text';
    block.content = { format: 'richtext', doc: editor.getJSON() };
  }

  function refresh() {
    host.querySelector('[data-rich-table]').hidden = !editor.isActive('table');
    host.querySelector('[data-rich-media]').hidden = !editor.isActive('mediaImage') && !editor.isActive('mediaVideo');
    for (const control of host.querySelectorAll('[data-rich-command]')) {
      const command = control.dataset.richCommand;
      control.setAttribute('aria-pressed', String(editor.isActive(command)));
      if (command === 'undo' || command === 'redo') control.disabled = !editor.can()[command]();
    }
    const heading = editor.getAttributes('heading').level;
    host.querySelector('[data-rich-style]').value = heading ? String(heading) : 'paragraph';
    const text = editor.getText().trim();
    host.querySelector('[data-rich-count]').textContent = `${text ? text.split(/\s+/u).length : 0} слов`;
  }

  /** Позиция фиксируется до загрузки: файл вставляется туда, где стоял курсор. */
  async function insertFiles(files) {
    let bookmark = editor.state.selection.getBookmark();
    const mapBookmark = ({ transaction }) => { bookmark = bookmark.map(transaction.mapping); };
    editor.on('transaction', mapBookmark);
    try {
      host.setAttribute('aria-busy', 'true');
      for (const file of files) {
        message('Загружаю ' + file.name + '…');
        const result = await upload(file);
        if (editor.isDestroyed) return;
        // За время сети текст мог измениться: ProseMirror сопоставляет сохранённую позицию.
        const selection = bookmark.resolve(editor.state.doc);
        editor.view.dispatch(editor.state.tr.setSelection(selection));
        editor.chain().focus().insertContent({ type: file.type.startsWith('image/') ? 'mediaImage' : 'mediaVideo',
          attrs: { assetId: result.id, alt: file.name.replace(/\.[^.]+$/, '') } }).run();
        bookmark = editor.state.selection.getBookmark();
      }
      message('Файл добавлен. Сохраните урок.');
    } catch (error) { message(error.editorMessage || window.CourseLessons.errorText(error), true); }
    finally { host.removeAttribute('aria-busy'); editor.off('transaction', mapBookmark); }
  }

  function linkDialog() {
    const selection = editor.state.selection;
    const current = editor.getAttributes('link').href || '';
    const modal = AppUI.modal({ title: 'Ссылка', html: `<form><label class="field">Адрес HTTPS<input name="href" type="url" placeholder="https://…" value="${esc(current)}" required></label><div class="course-actions"><button type="submit" class="btn btn-primary">Добавить ссылку</button>${current ? '<button type="button" class="btn btn-outline" data-unlink>Убрать ссылку</button>' : ''}</div><p role="alert" data-link-error></p></form>` });
    modal.body.querySelector('form').onsubmit = event => {
      event.preventDefault();
      const href = modal.body.querySelector('input').value;
      if (!AppMD.safeHttps(href)) { modal.body.querySelector('[data-link-error]').textContent = 'Укажите адрес HTTPS без логина и пароля.'; return; }
      editor.chain().focus().setTextSelection({ from: selection.from, to: selection.to }).extendMarkRange('link')
        .setLink({ href }).run();
      if (selection.empty && !current) editor.chain().focus().insertContent(href).unsetLink().run();
      modal.close();
    };
    modal.body.querySelector('[data-unlink]')?.addEventListener('click', () => { editor.chain().focus().unsetLink().run(); modal.close(); });
    modal.body.querySelector('input').focus();
  }

  function mediaDialog(kind, edit = false) {
    const name = kind === 'image' ? 'mediaImage' : 'mediaVideo';
    const attrs = edit ? editor.getAttributes(name) : {};
    let bookmark = editor.state.selection.getBookmark(), uploading = false;
    const mapBookmark = ({ transaction }) => { bookmark = bookmark.map(transaction.mapping); };
    editor.on('transaction', mapBookmark);
    const modal = AppUI.modal({ title: edit ? 'Описание медиа' : kind === 'image' ? 'Добавить изображение' : 'Добавить видео',
      beforeClose: () => {
        if (!uploading) return true;
        modal.body.querySelector('[data-media-notice]').textContent = 'Дождитесь завершения загрузки.';
        return false;
      },
      onClose: () => editor.off('transaction', mapBookmark), html: `<form>
      ${edit ? '' : `<label class="field">${kind === 'image' ? 'Изображение PNG, JPEG или WebP' : 'Видео MP4 или WebM'}<input name="file" type="file" accept="${kind === 'image' ? 'image/png,image/jpeg,image/webp' : 'video/mp4,video/webm'}" required></label>`}
      ${kind === 'image' ? `<label class="field">Описание изображения<input name="alt" value="${esc(attrs.alt)}" maxlength="1000" required placeholder="Что изображено — для тех, кто не видит картинку"></label>` : `<label class="field">Расшифровка видео<textarea name="transcript">${esc(attrs.transcript)}</textarea></label>`}
      <label class="field">Подпись <span class="muted">· необязательно</span><input name="caption" value="${esc(attrs.caption)}" maxlength="1000"></label>
      <button type="submit" class="btn btn-primary">${edit ? 'Применить' : 'Вставить в урок'}</button><p role="status" data-media-notice></p></form>` });
    modal.body.querySelector('form').onsubmit = async event => {
      event.preventDefault();
      const form = event.target, submit = form.querySelector('[type=submit]');
      submit.disabled = true;
      uploading = true;
      try {
        const values = Object.fromEntries(new FormData(form));
        let assetId = attrs.assetId;
        if (!edit) {
          form.querySelector('[data-media-notice]').textContent = 'Загрузка…';
          assetId = (await upload(values.file)).id;
        }
        if (editor.isDestroyed) { uploading = false; modal.close(); return; }
        const updated = { ...attrs, assetId, caption: values.caption, ...(kind === 'image' ? { alt: values.alt } : { transcript: values.transcript }) };
        editor.view.dispatch(editor.state.tr.setSelection(bookmark.resolve(editor.state.doc)));
        if (edit) editor.commands.updateAttributes(name, updated);
        else editor.commands.insertContent({ type: name, attrs: updated });
        uploading = false;
        modal.close();
      } catch (error) { form.querySelector('[data-media-notice]').textContent = error.editorMessage || CourseLessons.errorText(error); }
      finally { uploading = false; submit.disabled = false; }
    };
  }

  function tableDialog() {
    const modal = AppUI.modal({ title: 'Вставить таблицу', html: `<form><div class="course-editor-grid"><label class="field">Столбцов<input name="cols" type="number" value="3" min="1" max="20" required></label><label class="field">Строк с данными<input name="rows" type="number" value="2" min="1" max="199" required></label></div><p class="muted">Заголовки и данные редактируются прямо в ячейках.</p><button class="btn btn-primary" type="submit">Вставить таблицу</button></form>` });
    modal.body.querySelector('form').onsubmit = event => {
      event.preventDefault();
      const values = new FormData(event.target);
      editor.chain().focus().insertTable({ rows: Number(values.get('rows')) + 1, cols: Number(values.get('cols')), withHeaderRow: true }).run();
      modal.close();
    };
  }

  host.querySelector('[data-rich-style]').onchange = event => {
    if (event.target.value === 'paragraph') editor.chain().focus().setParagraph().run();
    else editor.chain().focus().setHeading({ level: Number(event.target.value) }).run();
  };
  // Кнопки не забирают выделение текста при нажатии мышью.
  host.querySelector('.rich-toolbar').addEventListener('mousedown', event => { if (event.target.closest('button')) event.preventDefault(); });
  host.addEventListener('click', event => {
    const table = event.target.closest('[data-rich-table-command]');
    if (table) { editor.chain().focus()[table.dataset.richTableCommand]().run(); return; }
    if (event.target.closest('[data-rich-edit-media]')) { mediaDialog(editor.isActive('mediaImage') ? 'image' : 'video', true); return; }
    if (event.target.closest('[data-rich-remove-media]')) { editor.chain().focus().deleteSelection().run(); return; }
    const command = event.target.closest('[data-rich-command]')?.dataset.richCommand;
    if (!command) return;
    if (command === 'table') tableDialog();
    else if (command === 'image' || command === 'video') mediaDialog(command);
    else if (command === 'link') linkDialog();
    else if (command === 'callout') editor.chain().focus().toggleWrap('callout').run();
    else if (['undo', 'redo'].includes(command)) editor.chain().focus()[command]().run();
    else editor.chain().focus()['toggle' + command[0].toUpperCase() + command.slice(1)]().run();
  });
  refresh();
  return { destroy: () => editor.destroy(), focus: () => editor.commands.focus(), sync };
}
