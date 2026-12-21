/* Цена разового пакета: страну определяет сервер по IP. */
(async function () {
  const format = (amount, currency) => new Intl.NumberFormat('ru-RU', {
    style: 'currency', currency, currencyDisplay: 'narrowSymbol', minimumFractionDigits: Number.isInteger(amount) ? 0 : 2,
    maximumFractionDigits: 2
  }).format(amount);

  try {
    const response = await fetch('/api/pricing', { cache: 'no-store', credentials: 'same-origin' });
    if (!response.ok) return;
    const price = await response.json();
    if (!['KZT', 'RUB', 'USD'].includes(price.currency)
        || !Number.isFinite(price.packAmount) || price.packAmount <= 0) return;
    document.querySelectorAll('[data-price-pack]').forEach((node) => {
      node.textContent = format(price.packAmount, price.currency);
    });
    document.querySelectorAll('[data-price-free]').forEach((node) => {
      node.textContent = format(0, price.currency);
    });
    if (Number.isInteger(price.freeReviewTasks) && price.freeReviewTasks >= 0) {
      document.querySelectorAll('[data-free-review-tasks]').forEach((node) => {
        node.textContent = `ИИ-разбор решений: ${price.freeReviewTasks} ${window.AppUI ? AppUI.plural(price.freeReviewTasks, ['задача', 'задачи', 'задач']) : 'задачи'} на выбор, повторные попытки по ним не ограничены`;
      });
    }
  } catch (_) {
    // Без API остаётся международная цена из разметки; заявка доступна.
  }
})();
