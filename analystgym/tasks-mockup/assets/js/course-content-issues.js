/* Сообщение о проблеме содержит контекст блока и только явно приложенные ответы. */
window.CourseContentIssues = (function () {
  const { path, errorText } = CourseLessons;
  let dialog;
  window.addEventListener('ag:before-account-change', () => dialog?.close());

  function attach(host, document, run, widgets, checks, active) {
    const placements = new Map([...host.querySelectorAll('.lesson-placement')].map(item => [item.id, item]));
    for (const block of document.blocks) {
      const placement = placements.get('placement-' + path(block.id));
      if (!placement) continue;
      const trigger = window.document.createElement('button');
      trigger.className = 'btn btn-ghost btn-sm';
      trigger.type = 'button';
      trigger.textContent = 'Сообщить об ошибке';
      trigger.onclick = () => open(run, block, widgets(), checks.get(block.id), active);
      placement.append(trigger);
    }
  }

  function open(run, block, widgets, checkId, active) {
    const canShare = block.type === 'quiz';
    const modal = AppUI.modal({ title: 'Сообщить об ошибке', html: `<form>
      <label class="field">Что нужно исправить?<textarea name="message" maxlength="2000" required></textarea></label>
      <p class="muted">К сообщению автоматически добавится ссылка на этот блок. Уберите из текста пароли и токены.</p>
      ${canShare ? `<label class="field"><span>${checkId ? 'Приложить ответы последней проверки в этом уроке' : 'Приложить сохранённые ответы теста'}</span><input type="checkbox" name="shareSolution"></label>` : ''}
      <button class="btn btn-primary btn-sm" type="submit">Отправить</button><p role="status" data-issue-status></p>
    </form>` });
    dialog = modal;
    const form = modal.body.querySelector('form');
    const status = form.querySelector('[data-issue-status]');
    const submit = form.querySelector('[type=submit]');
    let pending;
    form.addEventListener('submit', async event => {
      event.preventDefault();
      if (!active() || submit.disabled) return;
      const message = form.elements.message.value.trim();
      const shareSolution = canShare && form.elements.shareSolution.checked;
      if (!message) { status.textContent = 'Опишите проблему.'; return; }
      const candidate = { message, shareSolution, ...(checkId ? { checkId } : {}) };
      if (pending && JSON.stringify(pending.body) !== JSON.stringify(candidate)) {
        status.textContent = 'Исход первой отправки неизвестен. Восстановите её поля и повторите отправку.';
        const restore = window.document.createElement('button');
        restore.type = 'button'; restore.className = 'btn btn-outline btn-sm'; restore.textContent = 'Восстановить сообщение';
        restore.onclick = () => {
          form.elements.message.value = pending.body.message;
          if (canShare) form.elements.shareSolution.checked = pending.body.shareSolution;
          form.requestSubmit();
        };
        status.append(' ', restore);
        return;
      }
      submit.disabled = true;
      try {
        if (shareSolution && !checkId) {
          const quiz = widgets.find(item => item.id === block.id);
          if (quiz && !await quiz.widget.flush()) {
            status.textContent = 'Сначала сохраните ответы теста или отправьте сообщение без них.';
            return;
          }
        }
        if (!active()) return;
        pending ||= { body: candidate, key: crypto.randomUUID() };
        status.textContent = 'Отправка…';
        await Api.post(`/api/learning/runs/${path(run.id)}/blocks/${path(block.id)}/issues`, pending.body, { 'Idempotency-Key': pending.key });
        if (active()) modal.body.innerHTML = '<p role="status">Сообщение передано редакторам курса.</p>';
      } catch (error) {
        if (error.status && error.status < 500 && ![408, 429].includes(error.status)) pending = null;
        if (active()) status.textContent = errorText(error);
      } finally { submit.disabled = false; }
    });
    form.elements.message.focus();
  }

  return { attach };
})();
