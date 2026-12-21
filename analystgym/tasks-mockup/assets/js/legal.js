/* Юридические страницы: только шапка и подвал, сам текст лежит в разметке и читается без JS. */
document.addEventListener('DOMContentLoaded', async () => {
  try { await Api.ready; } catch (e) { /* документ должен открываться и без сервера */ }
  AppUI.mountHeader('');
  AppUI.mountFooter();
});
