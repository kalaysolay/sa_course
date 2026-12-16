// Локальная сборка курса использует штатные HTTP-контракты и неизменяемые релизы.
import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';
import net from 'node:net';
import { fileURLToPath } from 'node:url';
import { execFileSync, spawn } from 'node:child_process';
import { Resvg } from '@resvg/resvg-js';

const here = path.dirname(fileURLToPath(import.meta.url));
const root = path.resolve(here, '../../..');
const backend = path.join(root, 'analystgym/backend');
const command = process.argv[2] || 'attach';
const standalone = ['standalone', 'stop'].includes(command) || process.argv.includes('--standalone');
const work = path.join(root, 'analystgym/local-course-demo', standalone ? 'runtime' : 'idea');
const envFile = path.join(root, 'analystgym/local-course-demo/.env');
const stateFile = path.join(work, 'state.json');
const jar = path.join(backend, 'app/build/libs/app-0.1.0.jar');
const runtimeJar = path.join(work, 'analystgym-course-demo.jar');
const container = 'analystgym-course-demo-postgres';
const slug = 'system-analysis-local-demo';
const digest = value => crypto.createHash('sha256').update(value).digest('hex');
const sleep = ms => new Promise(resolve => setTimeout(resolve, ms));
const read = file => fs.readFileSync(file, 'utf8').replace(/^\uFEFF/, '');
const optional = file => fs.existsSync(file) ? read(file) : '';
fs.mkdirSync(work, { recursive: true });
// На Windows антивирус может ненадолго удержать файл. Незавершённую атомарную запись читаем при повторном запуске.
let state = fs.existsSync(stateFile + '.tmp') ? JSON.parse(read(stateFile + '.tmp'))
  : fs.existsSync(stateFile) ? JSON.parse(read(stateFile)) : { lessons: {}, assets: {} };
const save = () => {
  fs.writeFileSync(stateFile + '.tmp', JSON.stringify(state, null, 2));
  for (let attempt = 0; ; attempt++) {
    try { fs.renameSync(stateFile + '.tmp', stateFile); return; }
    catch (error) {
      if (!['EPERM', 'EBUSY', 'EACCES'].includes(error.code) || attempt >= 20) throw error;
      Atomics.wait(new Int32Array(new SharedArrayBuffer(4)), 0, 0, 50);
    }
  }
};

// Случайные реквизиты остаются только в игнорируемом .env; исходники и отчёт их не содержат.
if (!fs.existsSync(envFile)) {
  fs.mkdirSync(path.dirname(envFile), { recursive: true });
  const secret = () => crypto.randomBytes(24).toString('hex');
  fs.writeFileSync(envFile, Object.entries({ DEMO_PORT: '5188', DEMO_DB_PORT: '55439',
    APP_DB_USER: 'course_demo', APP_DB_PASSWORD: secret(), APP_JWT_SECRET: secret(),
    DEMO_AUTHOR_EMAIL: 'author@course-demo.local', DEMO_AUTHOR_PASSWORD: secret(),
    DEMO_STUDENT_EMAIL: 'student@course-demo.local', DEMO_STUDENT_PASSWORD: secret()
  }).map(([key, value]) => `${key}=${value}`).join('\n') + '\n', { mode: 0o600 });
}
const config = Object.fromEntries(read(envFile).trim().split(/\r?\n/).filter(line => line && !line.startsWith('#')).map(line => {
  const split = line.indexOf('='); return [line.slice(0, split), line.slice(split + 1)];
}));
const base = standalone ? `http://127.0.0.1:${config.DEMO_PORT}` : 'http://localhost:8080';
const environment = { ...process.env, ...config,
  APP_DB_URL: `jdbc:postgresql://127.0.0.1:${config.DEMO_DB_PORT}/course_demo`,
  POSTGRES_USER: config.APP_DB_USER, POSTGRES_PASSWORD: config.APP_DB_PASSWORD, POSTGRES_DB: 'course_demo',
  FEATURES_INTERACTIVE_LESSONS_ENABLED: 'true', APP_COOKIES_SECURE: 'false', LABS_ENABLED: 'false',
  LABS_REST_ENABLED: 'false', LABS_SQL_ENABLED: 'false', ANALYTICS_METRIKA_ID: '', APP_MAIL_ENABLED: 'false'
};
const cli = (name, args, options = {}) => execFileSync(name, args, {
  cwd: backend, env: environment, encoding: 'utf8', windowsHide: true, stdio: ['pipe', 'pipe', 'pipe'], ...options
}).trim();
const docker = (...args) => cli('docker', args);
const alive = pid => { try { process.kill(pid, 0); return true; } catch { return false; } };

// Cookies и CSRF принадлежат отдельному клиенту; ответы с паролями не журналируются.
class Client {
  cookies = new Map();
  csrf = '';
  async request(method, route, body) {
    const headers = { Cookie: [...this.cookies].map(([key, value]) => `${key}=${value}`).join('; ') };
    const multipart = body instanceof FormData;
    if (method !== 'GET') {
      headers['X-XSRF-TOKEN'] = this.csrf;
      headers['Idempotency-Key'] = crypto.randomUUID();
      if (!multipart) headers['Content-Type'] = 'application/json';
    }
    const response = await fetch(base + route, { method, headers, signal: AbortSignal.timeout(60000),
      ...(body === undefined ? {} : { body: multipart ? body : JSON.stringify(body) }) });
    for (const cookie of response.headers.getSetCookie()) {
      const [pair] = cookie.split(';'); const at = pair.indexOf('=');
      this.cookies.set(pair.slice(0, at), pair.slice(at + 1));
    }
    const text = await response.text();
    let result; try { result = JSON.parse(text); } catch { result = text; }
    if (!response.ok) {
      const error = new Error(`${method} ${route}: HTTP ${response.status} ${JSON.stringify(result).slice(0, 1200)}`);
      error.status = response.status; throw error;
    }
    return result;
  }
  async init() { this.csrf = (await this.request('GET', '/api/auth/csrf')).token; return this; }
  async login(email, password) { await this.init(); await this.request('POST', '/api/auth/login', { email, password }); return this; }
}

async function start() {
  if (!fs.existsSync(jar)) throw new Error('Сначала выполните Gradle build (см. README.md).');
  try { docker('info', '--format', '{{.ServerVersion}}'); } catch { throw new Error('Запустите Docker Desktop и повторите команду.'); }
  let existing;
  try { existing = JSON.parse(docker('inspect', container))[0]; } catch { /* Новый отдельный контейнер. */ }
  if (existing && existing.Config.Labels?.['analystgym.local-course-demo'] !== 'true') throw new Error('Имя контейнера занято другой средой.');
  if (!existing) docker('run', '-d', '--name', container, '--label', 'analystgym.local-course-demo=true',
    '-p', `127.0.0.1:${config.DEMO_DB_PORT}:5432`, '-e', 'POSTGRES_USER', '-e', 'POSTGRES_PASSWORD', '-e', 'POSTGRES_DB',
    '-v', 'analystgym-course-demo-data:/var/lib/postgresql/data', 'postgres:16-alpine');
  else docker('start', container);
  for (let i = 0; ; i++) {
    try { docker('exec', container, 'pg_isready', '-U', config.APP_DB_USER, '-d', 'course_demo'); break; }
    catch { if (i >= 60) throw new Error('PostgreSQL не запустился.'); await sleep(500); }
  }
  if (!state.pid || !alive(state.pid)) {
    await new Promise((resolve, reject) => {
      const probe = net.createServer(); probe.once('error', () => reject(new Error(`Порт ${config.DEMO_PORT} занят. Измените DEMO_PORT в .env.`)));
      probe.listen(Number(config.DEMO_PORT), '127.0.0.1', () => probe.close(resolve));
    });
    const log = fs.openSync(path.join(work, 'application.log'), 'a');
    // JVM дочитывает классы по требованию: Gradle не должен заменять JAR работающего демо.
    fs.copyFileSync(jar, runtimeJar);
    const app = spawn('java', ['-jar', runtimeJar, '--server.address=127.0.0.1', `--server.port=${config.DEMO_PORT}`],
      { cwd: backend, env: environment, detached: true, windowsHide: true, stdio: ['ignore', log, log] });
    await new Promise((resolve, reject) => { app.once('spawn', resolve); app.once('error', reject); });
    state.pid = app.pid; save(); app.unref(); fs.closeSync(log);
  }
  for (let i = 0; ; i++) {
    try { const health = await fetch(base + '/api/health', { signal: AbortSignal.timeout(1500) }); if (health.ok) break; } catch { /* Ожидаем Flyway и HTTP. */ }
    if (i >= 120 || !alive(state.pid)) throw new Error('Приложение не запустилось: см. analystgym/local-course-demo/runtime/application.log');
    await sleep(500);
  }
  await ensureAccounts();
  await assemble();
}

/** Создаёт только аккаунты демо; существующим пользователям не меняет пароль или роль. */
async function ensureAccounts(targetEnvironment = environment) {
  const receipt = JSON.parse(cli('java', ['-jar', jar, '--bootstrap-staff'], { env: targetEnvironment, input: JSON.stringify([{ email: config.DEMO_AUTHOR_EMAIL,
    name: 'Автор демо курса', role: 'METHODIST', password: config.DEMO_AUTHOR_PASSWORD }]) }));
  if (receipt.some(account => !account.passwordMatches)) throw new Error('У существующего методиста другой пароль. Его реквизиты не изменены.');
  const student = await new Client().init();
  try { await student.request('POST', '/api/auth/register', { email: config.DEMO_STUDENT_EMAIL, password: config.DEMO_STUDENT_PASSWORD, name: 'Участник демо курса' }); }
  catch (error) {
    if (error.status !== 409) throw error;
    await student.login(config.DEMO_STUDENT_EMAIL, config.DEMO_STUDENT_PASSWORD);
  }
}

/** Подключается к приложению из IDEA, не запускает и не останавливает его процессы. */
async function attachExisting() {
  const health = await fetch(base + '/api/health', { signal: AbortSignal.timeout(5000) });
  if (!health.ok || (await health.json()).status !== 'UP') throw new Error('Запустите приложение из IDEA на localhost:8080.');
  const database = JSON.parse(docker('inspect', 'analystgym-pg'))[0];
  const settings = Object.fromEntries(database.Config.Env.map(value => {
    const index = value.indexOf('='); return [value.slice(0, index), value.slice(index + 1)];
  }));
  const port = database.NetworkSettings.Ports['5432/tcp'].find(binding => binding.HostIp === '127.0.0.1');
  if (!port || !settings.POSTGRES_USER || !settings.POSTGRES_DB || !settings.POSTGRES_PASSWORD) throw new Error('Не найдены настройки локальной БД analystgym-pg.');
  const backup = path.join(work, 'before-import.dump');
  if (!fs.existsSync(backup)) {
    const bytes = execFileSync('docker', ['exec', 'analystgym-pg', 'pg_dump', '-U', settings.POSTGRES_USER,
      '-d', settings.POSTGRES_DB, '--format=custom'], { windowsHide: true, maxBuffer: 256 * 1024 * 1024 });
    fs.writeFileSync(backup, bytes); console.log('Резервная копия БД: ' + backup);
  }
  await ensureAccounts({ ...environment, APP_DB_URL: `jdbc:postgresql://127.0.0.1:${port.HostPort}/${settings.POSTGRES_DB}`,
    APP_DB_USER: settings.POSTGRES_USER, APP_DB_PASSWORD: settings.POSTGRES_PASSWORD });
  await assemble();
}

function packages(moduleId) {
  const curriculum = JSON.parse(read(path.join(root, 'course/curriculum.yaml')));
  const modules = curriculum.modules.filter(module => !moduleId || module.id === moduleId);
  const ready = modules.map(module => ({ ...module, topics: module.sections.flatMap(section => section.topics)
    .filter(topic => {
      const directory = path.join(root, 'output', module.id, topic.id);
      const manifest = path.join(directory, 'lesson-manifest.json');
      return fs.existsSync(manifest) && JSON.parse(read(manifest)).status === 'COMPLETED' && fs.existsSync(path.join(directory, 'lecture.md'));
    }).sort((a, b) => a.course_order - b.course_order) })).filter(module => module.topics.length);
  if (!ready.length) throw new Error(`Нет готовых уроков для ${moduleId || 'курса'} в программе.`);
  return ready;
}

async function assemble(moduleId) {
  const modules = packages(moduleId);
  if (state.pendingModule && state.pendingModule !== moduleId) {
    throw new Error(`Сначала завершите обновление модуля ${state.pendingModule}.`);
  }
  const author = await new Client().login(config.DEMO_AUTHOR_EMAIL, config.DEMO_AUTHOR_PASSWORD);
  let draft = (await author.request('GET', '/api/admin/courses')).find(course => course.slug === slug);
  if (moduleId && !draft?.currentReleaseId) throw new Error('Выборочное обновление доступно для опубликованного курса.');
  if (!draft) draft = await author.request('POST', '/api/admin/courses', { slug, title: 'Системный анализ — демо курса',
    description: 'Готовые лекции и упражнения курса на сквозном проекте Compliance. Практика выполняется самостоятельно; отметка о прочтении сохраняется в аккаунте.',
    audience: 'Аналитики, которые изучают требования, архитектуру, интеграции и SQL.',
    outcomes: ['Разбирать работу аналитика и требования к системе', 'Моделировать процессы и интеграции', 'Работать с данными и SQL на учебных примерах'] });
  if (state.courseId && state.courseId !== draft.id) throw new Error('Состояние импорта относится к другой базе.');
  if (state.draftVersion != null && draft.version !== state.draftVersion) throw new Error('Черновик изменён в редакторе. Автоматический импорт остановлен, чтобы сохранить ваши правки.');
  if (state.releaseId && state.releaseId !== draft.currentReleaseId) throw new Error('Текущий релиз изменился после импорта. Сверьте состояние курса перед обновлением.');
  if (moduleId) {
    const { title, topics } = modules[0];
    const target = draft.modules.find(module => module.title === title);
    if (target?.lessons.length !== topics.length || topics.some((topic, index) => target.lessons[index].title !== topic.title)) {
      throw new Error(`${moduleId}: выборочное обновление требует уже импортированной программы модуля.`);
    }
    if (!state.pendingModule && state.publishedVersion !== draft.version) throw new Error('В курсе есть неопубликованные изменения. Завершите полный импорт перед обновлением модуля.');
    state.pendingModule = moduleId;
  }
  state.courseId = draft.id;
  const track = version => { state.draftVersion = version; draft.version = version; save(); };
  track(draft.version);
  const coursePath = '/api/admin/courses/' + draft.id;
  for (const module of modules) {
    let target = draft.modules.find(item => item.title === module.title);
    if (!target) {
      draft = await author.request('POST', coursePath + '/modules', { expectedVersion: draft.version, title: module.title, position: draft.modules.length });
      track(draft.version); target = draft.modules.at(-1);
    }
    for (const topic of module.topics) {
      const directory = path.join(root, 'output', module.id, topic.id);
      const lecture = read(path.join(directory, 'lecture.md'));
      const exercises = optional(path.join(directory, 'exercises.md'));
      const answers = optional(path.join(directory, 'answers.md'));
      const project = optional(path.join(directory, 'project/task.md'));
      const sources = optional(path.join(directory, 'sources.md'));
      const hash = digest(JSON.stringify({ lecture, exercises, answers, project, sources }));
      if (state.lessons[topic.id]?.hash === hash) continue;
      let lesson = target.lessons.find(item => item.title === topic.title);
      if (!lesson) {
        draft = await author.request('POST', coursePath + '/lessons', { expectedVersion: draft.version, moduleId: target.id,
          position: target.lessons.length, title: topic.title, objective: `Урок ${topic.course_order}. ${topic.title}`,
          durationMinutes: Math.max(10, Math.round(lecture.split(/\s+/).length / 140)), preview: topic.course_order === 1 });
        track(draft.version); target = draft.modules.find(item => item.id === target.id); lesson = target.lessons.at(-1);
      }
      const lessonPath = coursePath + '/lessons/' + lesson.id;
      // Ответы проходят только через закрытый импорт. Видимый документ затем собирается по разделам.
      if (answers.trim()) track((await author.request('POST', lessonPath + '/import', { expectedVersion: draft.version, answersMarkdown: answers })).version);
      const blocks = [];
      const block = (type, section, content) => blocks.push({ id: crypto.randomUUID(), type, section, content });
      const text = (section, source) => { if (source.trim()) block('text', section, { format: 'markdown', source }); };
      async function upload(file) {
        const data = fs.readFileSync(file);
        const key = digest(data);
        if (state.assets[key]) return state.assets[key];
        const extension = path.extname(file).toLowerCase();
        const mime = { '.svg': 'image/png', '.png': 'image/png', '.jpg': 'image/jpeg', '.jpeg': 'image/jpeg', '.webp': 'image/webp', '.pdf': 'application/pdf', '.csv': 'text/csv' }[extension] || 'text/plain';
        const bytes = extension === '.svg' ? new Resvg(data, { background: 'white' }).render().asPng() : data;
        const form = new FormData(); form.append('purpose', 'author_content');
        form.append('file', new Blob([bytes], { type: mime }), path.basename(file) + (extension === '.svg' ? '.png' : ''));
        const asset = await author.request('POST', '/api/assets/uploads', form);
        if (asset.state !== 'ready') throw new Error(`Файл не принят: ${file}: ${asset.error}`);
        state.assets[key] = { id: asset.id, mime }; save(); return state.assets[key];
      }
      async function markdown(section, source, sourceDirectory) {
        // Выносим локальные ссылки в типизированные блоки. В кодовых примерах ссылки не трогаем.
        const parts = source.split(/(^```[^\n]*\n[\s\S]*?^```[^\n]*$)/gm);
        let buffer = '';
        const flush = () => { text(section, buffer); buffer = ''; };
        for (const part of parts) {
          if (part.startsWith('```')) { buffer += part; continue; }
          let end = 0;
          for (const match of part.matchAll(/(!?)\[([^\]]*)\]\(([^)\s]+)(?:\s+"[^"]*")?\)/g)) {
            const [, image, label, href] = match;
            buffer += part.slice(end, match.index); end = match.index + match[0].length;
            if (/^(?:[a-z][a-z0-9+.-]*:|#)/i.test(href)) { buffer += match[0]; continue; }
            const clean = decodeURIComponent(href.split('#')[0]);
            if (/(?:^|\/)answers\.md$/i.test(clean)) { buffer += `${label} (ответы находятся у автора курса)`; continue; }
            let file = path.resolve(sourceDirectory, clean);
            if (!fs.existsSync(file)) file = path.resolve(root, clean);
            if (!file.startsWith(root + path.sep) || !fs.existsSync(file) || !fs.statSync(file).isFile()) {
              throw new Error(`Не найдена ссылка ${href} в ${directory}`);
            }
            const asset = await upload(file); flush();
            if (image && asset.mime.startsWith('image/')) {
              const presentation = file.endsWith('.diagram.svg') ? { presentation: 'diagram' } : {};
              block('image', section, { assetId: asset.id, alt: label || path.basename(file), ...presentation });
            } else block('material', section, { assetId: asset.id, title: label || path.basename(file) });
          }
          buffer += part.slice(end);
        }
        flush();
      }
      await markdown('lecture', lecture, directory);
      await markdown('practice', exercises, directory);
      await markdown('practice', project, path.join(directory, 'project'));
      await markdown('materials', sources, directory);
      const document = { schemaVersion: 1, lessonId: lesson.id, blocks };
      track((await author.request('PUT', lessonPath + '/document', { expectedVersion: draft.version, document })).version);
      state.lessons[topic.id] = { id: lesson.id, hash, order: topic.course_order, module: module.id, blocks: blocks.length, practice: Boolean(exercises.trim()) }; save();
      console.log(`Урок ${topic.course_order}: ${topic.title}`);
    }
  }
  if (state.publishedVersion !== draft.version) {
    let preflight = await author.request('POST', coursePath + '/preflights', { expectedVersion: draft.version });
    for (let i = 0; !['passed', 'failed'].includes(preflight.status) && i < 100; i++) { await sleep(100); preflight = await author.request('GET', preflight.statusUrl); }
    if (preflight.status !== 'passed') throw new Error('Публикация: ' + JSON.stringify(preflight.fieldErrors));
    const release = await author.request('POST', coursePath + '/releases', { expectedDraftVersion: draft.version, preflightId: preflight.id });
    state.releaseId = release.id; state.publishedVersion = draft.version; save();
  }
  delete state.pendingModule;
  state.url = `${base}/course.html?id=${slug}`; save();
  console.log(`Готово: ${Object.keys(state.lessons).length} уроков. ${state.url}`);
  console.log(`Реквизиты входа: ${envFile}`);
}

async function verify(moduleId) {
  const expected = packages(moduleId);
  const student = await new Client().login(config.DEMO_STUDENT_EMAIL, config.DEMO_STUDENT_PASSWORD);
  const author = await new Client().login(config.DEMO_AUTHOR_EMAIL, config.DEMO_AUTHOR_PASSWORD);
  const overview = await student.request('GET', '/api/courses/' + slug);
  const modules = moduleId ? overview.modules.filter(module => module.title === expected[0].title) : overview.modules;
  if (modules.length !== expected.length) throw new Error(`Не совпадает число опубликованных модулей${moduleId ? ` (${moduleId})` : ''}: ${modules.length} из ${expected.length}.`);

  let lessons = 0;
  let practice = 0;
  const assets = new Set();
  const checkedLessons = [];
  for (const [moduleIndex, module] of expected.entries()) {
    const published = modules[moduleIndex];
    if (published.title !== module.title || published.lessons.length !== module.topics.length) {
      throw new Error(`${module.id}: программа опубликованного модуля не совпадает с исходной.`);
    }
    for (const [index, topic] of module.topics.entries()) {
      const lesson = published.lessons[index];
      if (lesson.title !== topic.title) throw new Error(`${topic.id}: в программе на позиции ${index + 1} указан урок «${lesson.title}».`);
      // Обычное чтение проверяет текущую публикацию, даже если прохождение закреплено за старой редакцией.
      const view = await student.request('GET', `/api/courses/${overview.id}/lessons/${lesson.id}`);
      const blocks = view.document.blocks;
      const sections = new Set(blocks.map(block => block.section));
      const directory = path.join(root, 'output', module.id, topic.id);
      if (!sections.has('lecture')) throw new Error(`${topic.id}: отсутствует лекция.`);
      const hasPractice = optional(path.join(directory, 'exercises.md')).trim() || optional(path.join(directory, 'project/task.md')).trim();
      if (hasPractice && !sections.has('practice')) throw new Error(`${topic.id}: отсутствует практика.`);
      if (optional(path.join(directory, 'sources.md')).trim() && !sections.has('materials')) throw new Error(`${topic.id}: отсутствуют материалы.`);
      if (sections.has('practice')) practice++;

      const answerPath = `/api/admin/courses/${overview.id}/lessons/${lesson.id}/import/answers`;
      const answer = (await author.request('GET', answerPath)).markdown?.trim();
      if (optional(path.join(directory, 'answers.md')).trim() && !answer) throw new Error(`${topic.id}: не импортированы закрытые ответы.`);
      const visibleSource = blocks.map(block => block.content?.source || '').join('\n');
      if (JSON.stringify(view).includes('answersMarkdown') || (answer && visibleSource.includes(answer))) {
        throw new Error(`${topic.id}: авторские ответы попали в документ ученика.`);
      }
      try { await student.request('GET', answerPath); throw new Error(`${topic.id}: ответы доступны ученику.`); }
      catch (error) { if (error.status !== 403) throw error; }

      for (const block of blocks.filter(block => block.content?.assetId)) {
        const { assetId } = block.content;
        if (assets.has(assetId)) continue;
        await student.request('GET', `/api/assets/${assetId}/content`);
        assets.add(assetId);
      }
      lessons++;
      if (moduleId) checkedLessons.push({ id: topic.id, order: topic.course_order, title: lesson.title });
    }
  }

  const run = await student.request('POST', `/api/courses/${slug}/enrollments`, {});
  const pinned = (await student.request('GET', `/api/learning/runs/${run.id}`)).overview.modules;
  const progressModule = (moduleId && pinned.find(module => module.id === modules[0].id)) || pinned[0];
  const first = `/api/learning/runs/${run.id}/lessons/${progressModule.lessons[0].id}`;
  const original = (await student.request('GET', first)).readAcknowledged;
  try {
    const changed = await student.request('PUT', first + '/read', { readAcknowledged: !original });
    const otherDevice = await new Client().login(config.DEMO_STUDENT_EMAIL, config.DEMO_STUDENT_PASSWORD);
    const restored = await otherDevice.request('GET', first);
    if (restored.readAcknowledged !== !original || restored.completed !== changed.completed) throw new Error('Прогресс не восстановился.');
  } finally { await student.request('PUT', first + '/read', { readAcknowledged: original }); }
  const report = { checkedAt: new Date().toISOString(), releaseId: overview.releaseId, modules: modules.length, lessons, practice,
    assets: assets.size, serverProgress: true, privateAnswers: true, url: `${base}/course.html?id=${slug}`,
    ...(moduleId ? { moduleId, checkedLessons } : {}) };
  fs.writeFileSync(path.join(work, moduleId ? `verification-${moduleId}.json` : 'verification.json'), JSON.stringify(report, null, 2));
  console.log(JSON.stringify(report, null, 2));
}

function stop() {
  if (state.pid && alive(state.pid)) {
    // Проверка полного пути JAR защищает другой процесс при повторном использовании PID.
    if (process.platform === 'win32') {
      const command = cli('powershell.exe', ['-NoProfile', '-Command', `(Get-CimInstance Win32_Process -Filter "ProcessId=${Number(state.pid)}").CommandLine`]);
      if (!command.includes(runtimeJar) && !command.includes(jar)) throw new Error('PID принадлежит другому процессу; остановка отменена.');
    }
    process.kill(state.pid);
  }
  docker('stop', container); delete state.pid; save(); console.log('Демо остановлено. Курс и прогресс сохранены.');
}

try {
  const moduleFlag = process.argv.indexOf('--module', 3);
  const moduleId = moduleFlag === -1 ? undefined : process.argv[moduleFlag + 1];
  if (moduleFlag !== -1 && (!['import', 'verify'].includes(command) || !/^M\d{2}$/.test(moduleId ?? ''))) {
    throw new Error('Использование: demo.mjs import|verify --module M03');
  }
  if (['start', 'attach'].includes(command)) await attachExisting();
  else if (command === 'standalone') await start();
  else if (command === 'verify') await verify(moduleId);
  else if (command === 'import') await assemble(moduleId);
  else if (command === 'stop') stop();
  else throw new Error('Команды: attach | import | verify | standalone | stop');
} catch (error) { console.error(error.message); process.exitCode = 1; }
