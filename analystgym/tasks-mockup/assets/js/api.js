/* ============================================================
   api.js — каталог, сессии и мутации через API того же origin.
   Встроенные задачи загружаются только в отдельном embedded-макете.
   Ошибка сервера не включает демо. ready завершается и при ошибке:
   страница показывает catalogError и возможность повторить загрузку.
   ============================================================ */

(function () {
  const JSON_HEADERS = { 'Content-Type': 'application/json' };

  function cookie(name) {
    const parts = (document.cookie || '').split(';');
    for (const part of parts) {
      const [key, ...rest] = part.trim().split('=');
      if (key === name) return decodeURIComponent(rest.join('='));
    }
    return null;
  }

  let refreshPromise = null;
  let accountChanged = false;

  function changeUser(user, announce) {
    const oldId = window.Store ? Store.owner() : (Api.user && Api.user.id);
    const nextId = user ? String(user.id) : null;
    if (oldId !== nextId) {
      window.dispatchEvent(new Event('ag:before-account-change'));
      if (window.Store) Store.setUser(nextId);
    } else if (window.Store && !Api.initialized) {
      Store.setUser(nextId);
    }
    Api.user = user;
    Api.initialized = true;
    if (announce) {
      try { localStorage.setItem('analystgym:auth-owner', nextId || 'guest'); } catch (error) { /* память */ }
    }
    window.dispatchEvent(new Event('ag:auth-changed'));
  }

  function accountError() {
    const error = new Error('Аккаунт изменился. Обновите страницу перед продолжением.');
    error.status = 409;
    error.body = { error: 'account_changed' };
    return error;
  }

  async function getJson(path) {
    return requestJson('GET', path);
  }

  async function postJson(path, body, extraHeaders) {
    return sendJson('POST', path, body, extraHeaders);
  }

  async function putJson(path, body) {
    return sendJson('PUT', path, body, null);
  }

  async function sendJson(method, path, body, extraHeaders) {
    return requestJson(method, path, body, extraHeaders);
  }

  // Повторяем только запрос, отклонённый с 401: транспортные ошибки мутаций не ретраим.
  async function requestJson(method, path, body, extraHeaders, recover = true, expectedUser) {
    if (accountChanged) throw accountError();
    const authPath = path.startsWith('/api/auth/');
    const owner = expectedUser === undefined ? (Api.user && String(Api.user.id)) : expectedUser;
    if (method !== 'GET') await ensureCsrf();
    const multipart = typeof FormData !== 'undefined' && body instanceof FormData;
    const headers = Object.assign({}, method === 'GET' || multipart ? {} : JSON_HEADERS, extraHeaders || {});
    if (owner && (!authPath || path === '/api/auth/profile' || path === '/api/auth/password/change')) {
      headers['X-Account-ID'] = owner;
    }
    if (method !== 'GET') {
      const token = csrfToken || cookie('XSRF-TOKEN');
      if (token) headers['X-XSRF-TOKEN'] = token;
    }
    const response = await fetch(path, {
      method, credentials: 'same-origin', headers,
      ...(method === 'GET' ? {} : { body: multipart ? body : JSON.stringify(body || {}) }),
      signal: AbortSignal.timeout(multipart ? 300000 : 15000)
    });
    const canRefresh = !authPath || path === '/api/auth/me' || path === '/api/auth/profile'
      || path === '/api/auth/password/change';
    if (response.status === 401 && recover && canRefresh) {
      await refreshSession();
      if (owner && (!Api.user || owner !== String(Api.user.id))) throw accountError();
      return requestJson(method, path, body, extraHeaders, false, owner);
    }
    if (!response.ok) {
      const error = new Error(method + ' ' + path + ' -> ' + response.status);
      error.status = response.status;
      // Тело ошибки (код вида quota_exhausted) — для точных тостов.
      try {
        const errText = await response.text();
        error.body = errText ? JSON.parse(errText) : null;
      } catch (e) {
        error.body = null;
      }
      throw error;
    }
    // refresh/logout могут вернуть пустое тело — читаем как текст с запасом.
    const text = await response.text();
    return text ? JSON.parse(text) : {};
  }

  async function refreshSession() {
    if (refreshPromise) return refreshPromise;
    const refresh = async () => {
      // Другая вкладка могла уже обновить общие куки, пока мы ждали Web Lock.
      let probe = await fetch('/api/auth/me', { credentials: 'same-origin', signal: AbortSignal.timeout(15000) });
      let user;
      if (probe.ok) user = await probe.json();
      else {
        try { user = await requestJson('POST', '/api/auth/refresh', {}, null, false); }
        catch (error) {
          if (error.status !== 401) throw error;
          // Запасной путь для браузеров без Web Locks: сначала проверяем результат соседней вкладки.
          probe = await fetch('/api/auth/me', { credentials: 'same-origin', signal: AbortSignal.timeout(15000) });
          if (!probe.ok) {
            Api.user = null;
            window.dispatchEvent(new Event('ag:session-expired'));
            throw error;
          }
          user = await probe.json();
        }
      }
      const owner = window.Store ? Store.owner() : (Api.user && String(Api.user.id));
      if (owner && owner !== String(user.id)) {
        accountChanged = true;
        window.dispatchEvent(new Event('ag:before-account-change'));
        window.location.reload();
        throw accountError();
      }
      changeUser(user, true);
      return user;
    };
    refreshPromise = (window.navigator && navigator.locks
      ? navigator.locks.request('analystgym:refresh', refresh) : refresh())
      .finally(() => { refreshPromise = null; });
    return refreshPromise;
  }

  /**
   * Черновики, написанные до входа. Новому аккаунту переносим их молча: их писал тот же человек.
   * При входе в существующий аккаунт спрашиваем: компьютером могли пользоваться несколько людей.
   * Решение, которое человек только что отправлял, переносим всегда — он сам об этом попросил.
   */
  async function offerGuestDrafts(newAccount = false) {
    if (!Api.user || !window.Store || !Store.guestDraftCount()) return;
    if (newAccount) { Store.importGuestDrafts(); Store.dismissGuestImport(); return; }
    const submitted = Store.submitIntent();
    if (!submitted && Store.all().guestImportOffered) return;
    if (document.readyState === 'loading') await new Promise(resolve => document.addEventListener('DOMContentLoaded', resolve, { once: true }));
    if (!window.AppUI) return;
    if (submitted) {
      if (!Store.guestDraftConflict(submitted)) { Store.importGuestDrafts(submitted); return; }
      const mine = await AppUI.confirm({
        title: 'Какое решение отправить?',
        text: 'В аккаунте уже есть черновик этой задачи. Если отправить написанное сейчас, оно заменит черновик аккаунта. '
          + 'Если открыть черновик аккаунта, написанное сейчас останется в этом браузере и будет видно без входа.',
        confirmText: 'Отправить написанное сейчас', cancelText: 'Открыть черновик аккаунта', dismissValue: null
      });
      if (mine) Store.importGuestDrafts(submitted, true);
      else Store.clearSubmitIntent();
      return; // Про остальные черновики спросим на следующей странице, а не вторым окном подряд.
    }
    Store.dismissGuestImport();
    const accept = await AppUI.confirm({
      title: 'Добавить черновики в аккаунт?',
      text: 'До входа в этом браузере начаты решения, задач: ' + Store.guestDraftCount() + '. '
        + 'Если их писали вы, добавьте их в свой аккаунт. Черновики, которые уже есть в аккаунте, не изменятся.',
      confirmText: 'Добавить', cancelText: 'Не добавлять'
    });
    if (accept) Store.importGuestDrafts();
  }

  window.addEventListener('storage', event => {
    if (event.key !== 'analystgym:auth-owner' || !Api.initialized) return;
    const current = Api.user ? String(Api.user.id) : 'guest';
    if (event.newValue === current) return;
    accountChanged = true;
    window.dispatchEvent(new Event('ag:before-account-change'));
    window.location.reload();
  });

  /* Прайминг CSRF перед КАЖДЫМ POST: сервер при некоторых условиях чистит куку
     XSRF-TOKEN на промежутке между запросами (session-стратегия + stateless-JWT),
     поэтому вчерашний токен может протухнуть — свежий прайм дешёвый и лечит всё.
     Сервер отдаёт маскированный токен телом /api/auth/csrf (кука XSRF-TOKEN — сырая,
     в заголовок идёт значение из тела: Boot по умолчанию включает
     XorCsrfTokenRequestAttributeHandler, и сырая кука в заголовке даёт 403).
     Ошибки глотаем: на file:// сервера нет, а POST там всё равно некуда слать. */
  let csrfToken = null;
  async function ensureCsrf() {
    try {
      const response = await fetch('/api/auth/csrf', { credentials: 'same-origin' });
      if (response.ok) {
        const data = await response.json();
        if (data && data.token) csrfToken = data.token;
      }
    } catch (error) {
      // Сервера рядом нет — следующий POST всё равно упадёт в fetch, это штатно для макета.
    }
  }

  // Серверный каталог заменяет предыдущий снимок целиком, включая пустые массивы.
  async function loadCatalog() {
    const [dict, tasks, collections] = await Promise.all([
      getJson('/api/dictionaries'), getJson('/api/tasks'), getJson('/api/collections')
    ]);
    if (!Array.isArray(tasks) || !Array.isArray(collections) || !dict || typeof dict !== 'object') {
      throw new Error('Некорректный ответ каталога');
    }
    Api.catalog = { tasks: tasks.map(t => ({ ...t, status: 'published' })), dictionaries: {
      levels: dict.levels || [], tags: dict.tags || [],
      collections: collections.map(c => ({ ...c, name: c.title }))
    } };
    Api.catalogError = null;
  }

  // Эталоны встроены только в отдельный макет. В серверной сборке этих файлов нет.
  async function loadDemo() {
    for (const name of ['data-tasks-1.js', 'data-tasks-2.js', 'data-tasks-3.js', 'questions.js']) {
      await new Promise((resolve, reject) => {
        const script = document.createElement('script');
        script.src = './assets/js/' + name;
        script.onload = resolve;
        script.onerror = () => reject(new Error('Не удалось загрузить данные демо'));
        document.head.appendChild(script);
      });
    }
  }

  const ready = Promise.resolve().then(async () => {
    const fileDemo = window.location.protocol === 'file:';
    Api.mode = fileDemo ? 'embedded' : 'unavailable';
    if (!fileDemo) {
      try { await getJson('/api/health'); Api.mode = 'server'; }
      catch (error) {
        // Отсутствие API у статического сервера — демо. Сбой доступного API демо не включает.
        if (error.status === 404) Api.mode = 'embedded';
      }
    }
    try {
      if (Api.mode === 'server') await loadCatalog();
      else if (Api.mode === 'embedded') await loadDemo();
      else throw new Error('Сервер недоступен');
    } catch (error) { Api.catalogError = error; }
    // Загружаем до ready и со старой кэшированной HTML-страницей, где нового script ещё нет.
    if (/(assessment|results)\.html$/.test(window.location.pathname || '') && !window.AssessmentSession) {
      try { await new Promise((resolve, reject) => {
        const script = document.createElement('script'); script.src = './assets/js/assessment-session.js';
        script.onload = resolve; script.onerror = () => reject(new Error('Не удалось загрузить диагностику'));
        document.head.appendChild(script);
      }); } catch (error) { Api.catalogError = error; }
    }
    try {
      changeUser(Api.mode === 'server' ? await Api.me() : null, Api.mode === 'server');
    } catch (error) {
      changeUser(null, false);
    }
    await offerGuestDrafts();
    return Api.mode;
  });

  const Api = {
    mode: 'unavailable',
    user: null,
    initialized: false,
    ready,
    catalog: { tasks: [], dictionaries: { levels: [], tags: [], collections: [] } },
    catalogError: null,
    loadCatalog,

    get: getJson,
    post: postJson,
    put: putJson,
    patch: (path, body) => sendJson('PATCH', path, body),
    delete: (path, body) => sendJson('DELETE', path, body),

    async getTask(id) {
      return getJson('/api/tasks/' + encodeURIComponent(id) + '/detail');
    },

    // Bcrypt ограничивает байты UTF-8, а не число символов кириллицы.
    validPassword(value) {
      return typeof value === 'string' && value.trim().length > 0 && value.length >= 8
        && new TextEncoder().encode(value).length <= 72;
    },

    /* ---------- вход (куки ставит сервер, сюда токены не возвращаются) ---------- */
    async register(email, password) {
      changeUser(await postJson('/api/auth/register', { email, password, consent: true, terms: true }), true);
      await offerGuestDrafts(true);
      return Api.user;
    },

    async login(email, password) {
      changeUser(await postJson('/api/auth/login', { email, password }), true);
      await offerGuestDrafts();
      return Api.user;
    },

    async logout() {
      await postJson('/api/auth/logout', {});
      changeUser(null, true);
    },

    async me() {
      const user = await getJson('/api/auth/me');
      Api.user = user;
      return user;
    },

    /* ---------- контур практики (Фаза 2): сервер, если есть и вошли ---------- */
    serverPractice() {
      return Api.mode === 'server' && !!Api.user;
    },

    async saveDraft(taskId, tabs, version) {
      return putJson('/api/tasks/' + encodeURIComponent(taskId) + '/draft', { tabs: tabs || [], version: version ?? null });
    },

    async getDraft(taskId) {
      try {
        return await getJson('/api/tasks/' + encodeURIComponent(taskId) + '/draft');
      } catch (error) {
        return null;
      }
    },

    async submitAttempt(taskId, tabs, idempotencyKey, taskVersion) {
      const extra = idempotencyKey ? { 'Idempotency-Key': idempotencyKey } : null;
      return postJson('/api/attempts', { taskId, tabs: tabs || [], taskVersion }, extra);
    },

    /** Сохраняем ключ и точное тело ДО POST. Неопределённый исход не разрешает новый ключ. */
    async submitReliable(taskId, tabs, taskVersion) {
      const owner = Store.owner();
      const observed = Store.lastSubmission(taskId)?.result.attemptId;
      const send = async () => {
        if (!owner || Store.owner() !== owner) throw accountError();
        const body = { taskId, tabs: tabs || [], taskVersion };
        const accepted = Store.lastSubmission(taskId);
        // Пока ждали Web Lock, соседняя вкладка уже получила ответ на то же действие.
        if (accepted && accepted.result.attemptId !== observed && JSON.stringify(accepted.body) === JSON.stringify(body)) return accepted.result;
        let pending = Store.pendingSubmission(taskId);
        if (pending && JSON.stringify(pending.body) !== JSON.stringify(body)) {
          const error = new Error('Сначала восстановите предыдущую отправку.');
          error.body = { error: 'pending_submission_changed' };
          throw error;
        }
        if (!pending) {
          pending = { key: 'web_' + crypto.randomUUID(), body };
          Store.savePendingSubmission(taskId, pending);
        }
        try {
          const result = await postJson('/api/attempts', pending.body, { 'Idempotency-Key': pending.key });
          if (Store.owner() !== owner) throw accountError();
          if (typeof result.attemptId !== 'string' || !result.attemptId.trim() || result.taskId !== taskId
              || !['queued', 'in_review', 'reviewed', 'failed'].includes(result.status)) {
            throw new Error('Неоднозначный ответ отправки');
          }
          Store.acceptSubmission(taskId, { body: pending.body, result });
          return result;
        } catch (error) {
          const code = error.body?.error;
          if (Store.owner() === owner && ([400, 402, 404, 413].includes(error.status) || code === 'task_changed')) {
            Store.clearPendingSubmission(taskId);
          }
          throw error;
        }
      };
      return navigator.locks ? navigator.locks.request('ag-submit:' + owner + ':' + taskId, send) : send();
    },

    getSubmission(key) { return getJson('/api/attempts/submissions/' + encodeURIComponent(key)); },
    getTaskContext(id) { return getJson('/api/attempts/' + encodeURIComponent(id) + '/context'); },
    getReviewLimits() { return getJson('/api/review/limits'); },

    async getAttempt(attemptId) {
      return getJson('/api/attempts/' + encodeURIComponent(attemptId));
    },

    async listAttempts(taskId) {
      try {
        return await getJson('/api/tasks/' + encodeURIComponent(taskId) + '/attempts');
      } catch (error) {
        return null;
      }
    },

    async getReference(taskId) {
      return getJson('/api/tasks/' + encodeURIComponent(taskId) + '/reference');
    },

    /* ---------- диагностика (Фаза 3): сервер, если есть и вошли ---------- */
    async getQuestions() {
      return getJson('/api/assessment/questions');
    },

    startAssessmentRun(id, token) { return postJson('/api/assessment/runs', { id }, token ? { 'X-Assessment-Token': token } : null); },
    getAssessmentRun(id, token) { return requestJson('GET', '/api/assessment/runs/' + encodeURIComponent(id), null, token ? { 'X-Assessment-Token': token } : null); },
    currentAssessmentRun() { return getJson('/api/assessment/runs/current'); },
    saveAssessmentRun(id, token, progress) { return sendJson('PUT', '/api/assessment/runs/' + encodeURIComponent(id), progress, token ? { 'X-Assessment-Token': token } : null); },
    finishAssessmentRun(id, token, progress) { return postJson('/api/assessment/runs/' + encodeURIComponent(id) + '/finish', progress, token ? { 'X-Assessment-Token': token } : null); },
    claimAssessmentRun(id, token) { return postJson('/api/assessment/runs/' + encodeURIComponent(id) + '/claim', {}, { 'X-Assessment-Token': token }); },
    assessmentSubmission(id) { return getJson('/api/assessment/submissions/' + encodeURIComponent(id)); },
    notifications() { return getJson('/api/notifications'); },
    reviewRevisions(id) { return getJson('/api/attempts/' + encodeURIComponent(id) + '/revisions'); },

    async submitAssessment(answers, durationSec) {
      return postJson('/api/assessment/submissions', { answers: answers || {}, durationSec: durationSec || 0 });
    },

    async assessmentHistory() {
      try {
        return await getJson('/api/assessment/submissions');
      } catch (error) {
        return null;
      }
    },

    async assessmentPlan(submissionId) {
      try {
        const query = submissionId ? '?submissionId=' + encodeURIComponent(submissionId) : '';
        return await getJson('/api/assessment/plan' + query);
      } catch (error) {
        return null;
      }
    },

    /* ---------- жалобы (Фаза 3, UC-S08) ---------- */    async fileComplaint(attemptId, reason, reviewRevision) {
      return postJson('/api/complaints', { attemptId, reason, reviewRevision });
    },

    async myComplaints() {
      try {
        return await getJson('/api/complaints/mine');
      } catch (error) {
        return null;
      }
    },

    /* ---------- предзапись на Pro (вместо paywall): гостевая ---------- */
    async submitWaitlist(email, phone, source) {
      return postJson('/api/waitlist', { email, phone, source: source || '', consent: true });
    },

    /* ---------- биллинг (Фаза 4): тарифы, заказы, Pro-статус ---------- */    async plans() {
      return getJson('/api/billing/plans');
    },

    async billingStatus() {
      try {
        return await getJson('/api/billing/status');
      } catch (error) {
        return null;
      }
    },

    async createOrder(plan) {
      return postJson('/api/billing/orders', { plan });
    },

    async redeemPromo(code) {
      return postJson('/api/billing/promocodes/redeem', { code });
    },

    async myOrders() {
      try {
        return await getJson('/api/billing/orders');
      } catch (error) {
        return null;
      }
    },

    async cancelSubscription(id) {
      return postJson('/api/billing/subscriptions/' + encodeURIComponent(id) + '/cancel', {});
    },

    /* ---------- кабинет (макет): серверные доработки после утверждения ---------- */    async updateProfile(name) {
      return putJson('/api/auth/profile', { name });
    },

    async changePassword(currentPassword, newPassword) {
      const result = await postJson('/api/auth/password/change', { currentPassword, newPassword });
      Api.user = null;
      window.dispatchEvent(new Event('ag:session-expired'));
      return result;
    },

    async myAttempts(limit) {
      try {
        const query = limit ? '?limit=' + encodeURIComponent(limit) : '';
        return await getJson('/api/attempts/mine' + query);
      } catch (error) {
        return null;
      }
    },

    async oauthStatus() {
      try {
        return await getJson('/api/auth/oauth2/status');
      } catch (error) {
        return { googleEnabled: false };
      }
    },

    /* Сброс пароля: запрос всегда «принят» (бэк не палит, есть ли email),
       подтверждение — по токену из письма (потребитель — login.html?mode=reset). */
    async requestPasswordReset(email) {
      return postJson('/api/auth/password/request', { email });
    },

    async confirmPasswordReset(token, password) {
      return postJson('/api/auth/password/confirm', { token, password });
    }
  };

  window.Api = Api;
})();
