/* ============================================================
   login.js — вход и регистрация.
   После успеха — редирект в ?next= (только свой .html) или в кабинет.
   Вошедшего сразу уводим туда же, формы ему ни к чему.
   ============================================================ */

(function () {
  const EMAIL_RE = /.+@.+\..+/;

  function showMessage(message, ok) {
    const box = document.getElementById('authError');
    box.textContent = message;
    box.style.borderColor = ok ? 'rgba(80,200,120,.45)' : 'rgba(255,107,107,.4)';
    box.classList.remove('hidden');
  }

  function showError(message) { showMessage(message, false); }

  function showOk(message) { showMessage(message, true); }

  function hideError() {
    document.getElementById('authError').classList.add('hidden');
    document.querySelectorAll('.field-error').forEach((node) => node.remove());
    document.querySelectorAll('[aria-invalid]').forEach((input) => {
      input.removeAttribute('aria-invalid');
      input.removeAttribute('aria-describedby');
    });
  }

  /** Показывает ошибки под своими полями и ставит курсор в первое: { id поля: текст }. true — ошибок нет. */
  function checkFields(errors) {
    const failed = Object.entries(errors).filter(([, message]) => message);
    failed.forEach(([id, message]) => {
      const input = document.getElementById(id);
      const note = document.createElement('p');
      note.className = 'field-error';
      note.id = id + 'Error';
      note.setAttribute('role', 'alert');
      note.textContent = message;
      input.setAttribute('aria-invalid', 'true');
      input.setAttribute('aria-describedby', note.id);
      // Флажок стоит внутри подписи: ошибка идёт после всей строки, а не между галочкой и текстом.
      (input.closest('.consent') || input).after(note);
    });
    if (failed.length) document.getElementById(failed[0][0]).focus();
    return !failed.length;
  }

  function emailError(email) {
    if (!email) return 'Укажите email.';
    return EMAIL_RE.test(email) ? '' : 'Проверьте email: похоже, в нём опечатка.';
  }

  function passwordError(password) {
    if (Api.validPassword(password)) return '';
    return password.trim().length && password.length >= 8
      ? 'Пароль слишком длинный, сократите его.' : 'Нужно минимум 8 символов.';
  }

  function nextUrl() {
    const raw = AppUI.qs('next') || '';
    // Редирект только на свои страницы, иначе — в кабинет.
    if (/^[a-z0-9-]+\.html(\?.*)?$/.test(raw)) return raw;
    return 'account.html';
  }

  function setMode(mode) {
    const login = mode === 'login';
    const register = mode === 'register';
    const resetRequest = mode === 'reset-request';
    const reset = mode === 'reset';
    document.getElementById('loginForm').classList.toggle('hidden', !login);
    document.getElementById('registerForm').classList.toggle('hidden', !register);
    document.getElementById('resetRequestForm').classList.toggle('hidden', !resetRequest);
    document.getElementById('resetConfirmForm').classList.toggle('hidden', !reset);
    document.getElementById('forgotLink').classList.toggle('hidden', !login);
    document.getElementById('authTitle').textContent =
      reset ? 'Новый пароль' : resetRequest ? 'Сброс пароля' : login ? 'Вход' : 'Регистрация';
    [['tabLogin', login], ['tabRegister', register]].forEach(([id, active]) => {
      const tab = document.getElementById(id);
      // Вместе с btn-ghost основной цвет не виден: активная вкладка не отличалась от соседней.
      tab.classList.toggle('btn-primary', active);
      tab.classList.toggle('btn-ghost', !active);
      tab.setAttribute('aria-selected', String(active));
    });
    // Человек пришёл с готовым решением: говорим, что оно не потерялось и уйдёт на разбор само.
    const note = document.getElementById('submitNote');
    note.classList.toggle('hidden', !(login || register) || !Store.submitIntent());
    note.textContent = `Решение сохранено. Сразу после ${login ? 'входа' : 'регистрации'} отправим его на разбор.`;
    hideError();
  }

  document.addEventListener('DOMContentLoaded', async () => {
    if (window.Api) await Api.ready;
    AppUI.mountHeader('');
    AppUI.mountFooter();

    if (window.Api) {
      try { await Api.ready; } catch (e) { /* без сервера формы мёртвые, скажем честно */ }
      if (Api.user) {
        window.location.href = nextUrl();
        return;
      }
    }

    const qsMode = AppUI.qs('mode') || 'login';
    // Ссылка из письма: ?mode=reset&token=... — сразу форма нового пароля.
    const resetToken = AppUI.qs('token') || '';
    const initial = qsMode === 'register' ? 'register'
      : qsMode === 'reset' && resetToken ? 'reset'
      : qsMode === 'reset' ? 'reset-request'
      : 'login';
    setMode(initial);
    if (window.Api && Api.mode !== 'server') showError('Сервер недоступен. Обновите страницу через минуту.');
    document.getElementById('tabLogin').addEventListener('click', () => setMode('login'));
    document.getElementById('tabRegister').addEventListener('click', () => setMode('register'));

    document.getElementById('loginForm').addEventListener('submit', async (event) => {
      event.preventDefault();
      hideError();
      const email = document.getElementById('loginEmail').value.trim();
      const password = document.getElementById('loginPassword').value;
      if (!checkFields({ loginEmail: email ? '' : 'Укажите email.', loginPassword: password ? '' : 'Введите пароль.' })) return;
      const btn = document.getElementById('loginBtn');
      btn.disabled = true;
      try {
        await Api.login(email, password);
        window.location.href = nextUrl();
      } catch (error) {
        showError(error && error.status === 401 ? 'Неверный email или пароль.' : 'Не удалось войти, попробуйте позже.');
      } finally {
        btn.disabled = false;
      }
    });

    document.getElementById('registerForm').addEventListener('submit', async (event) => {
      event.preventDefault();
      hideError();
      const email = document.getElementById('regEmail').value.trim();
      const password = document.getElementById('regPassword').value;
      // Флажки не отмечены заранее: согласие должно быть действием человека.
      const agreed = (id) => document.getElementById(id).checked;
      if (!checkFields({
        regEmail: emailError(email),
        regPassword: passwordError(password),
        regConsent: agreed('regConsent') ? '' : 'Без согласия на обработку данных аккаунт создать нельзя.',
        regTerms: agreed('regTerms') ? '' : 'Подтвердите возраст и примите оферту.'
      })) return;
      const btn = document.getElementById('regBtn');
      btn.disabled = true;
      try {
        await Api.register(email, password);
        window.location.href = nextUrl();
      } catch (error) {
        if (error && error.status === 409) {
          document.getElementById('loginEmail').value = email;
          checkFields({ regEmail: 'Такой email уже зарегистрирован. Перейдите на вкладку «Вход».' });
        } else if (error && error.status === 400) {
          checkFields({ regEmail: 'Сервер не принял email. Проверьте, нет ли в нём опечатки.' });
        } else showError('Не удалось зарегистрироваться, попробуйте позже.');
      } finally {
        btn.disabled = false;
      }
    });

    document.getElementById('forgotLink').addEventListener('click', () => setMode('reset-request'));

    document.getElementById('resetRequestForm').addEventListener('submit', async (event) => {
      event.preventDefault();
      hideError();
      const email = document.getElementById('resetEmail').value.trim();
      if (!checkFields({ resetEmail: emailError(email) })) return;
      const btn = document.getElementById('resetReqBtn');
      btn.disabled = true;
      try {
        await Api.requestPasswordReset(email);
        showOk('Готово: если такой аккаунт есть, письмо уже летит.');
      } catch (error) {
        showError('Не удалось отправить, попробуйте позже.');
      } finally {
        btn.disabled = false;
      }
    });

    document.getElementById('resetConfirmForm').addEventListener('submit', async (event) => {
      event.preventDefault();
      hideError();
      const password = document.getElementById('resetNew').value;
      if (!checkFields({ resetNew: passwordError(password) })) return;
      const btn = document.getElementById('resetConfirmBtn');
      btn.disabled = true;
      try {
        await Api.confirmPasswordReset(resetToken, password);
        window.location.href = 'login.html';
      } catch (error) {
        showError(error.status === 401 ? 'Ссылка устарела или уже использована — запросите новую.'
          : 'Не удалось изменить пароль. Проверьте пароль и повторите запрос.');
      } finally {
        btn.disabled = false;
      }
    });

    paintGoogle();
  });

  /* Вход через Google: кнопка появляется, только когда на сервере есть ключи. */
  async function paintGoogle() {
    const host = document.getElementById('googleBox');
    if (!host || !window.Api) return;
    let status = null;
    try { status = await Api.oauthStatus(); } catch (e) { status = null; }
    if (status && status.googleEnabled) {
      host.innerHTML = `
        <div class="row" style="gap:8px;align-items:center;margin:8px 0">
          <span class="muted" style="font-size:12px">или</span>
        </div>
        <button class="btn btn-outline" type="button" id="googleBtn" style="width:100%">Продолжить через Google</button>
        <p class="muted mt-16" style="font-size:12px">При первом входе через Google создаётся аккаунт. Продолжая, вы даёте <a href="consent.html" style="color:var(--accent)">согласие на обработку данных</a> и принимаете <a href="terms.html" style="color:var(--accent)">публичную оферту</a>.</p>`;
      document.getElementById('googleBtn').addEventListener('click', () => {
        window.location.href = '/api/auth/oauth2/google';
      });
    }
  }
})();
