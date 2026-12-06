import fs from 'node:fs/promises';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawn } from 'node:child_process';

// Проверяем отображение опубликованной лекции и её материалов во вьюере.
const runDir = path.dirname(fileURLToPath(import.meta.url));
const browser = spawn('C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe', [
  '--headless=new', '--disable-gpu', '--no-first-run', '--no-default-browser-check',
  '--remote-debugging-port=9338', `--user-data-dir=${path.join(runDir, 'qa-browser-profile')}`, 'about:blank'
], { windowsHide: true, stdio: 'ignore' });
let socket;
try {
  let tabs;
  for (let attempt = 0; attempt < 60; attempt++) {
    try { tabs = await (await fetch('http://127.0.0.1:9338/json/list')).json(); break; }
    catch { await new Promise(resolve => setTimeout(resolve, 250)); }
  }
  if (!tabs) throw new Error('Не запустился браузер проверки');
  socket = new WebSocket(tabs.find(tab => tab.type === 'page').webSocketDebuggerUrl);
  await new Promise((resolve, reject) => { socket.onopen = resolve; socket.onerror = reject; });
  let sequence = 0;
  const pending = new Map();
  socket.onmessage = event => {
    const message = JSON.parse(event.data);
    const waiter = pending.get(message.id);
    if (!waiter) return;
    pending.delete(message.id);
    message.error ? waiter.reject(new Error(JSON.stringify(message.error))) : waiter.resolve(message.result);
  };
  const call = (method, params = {}) => new Promise((resolve, reject) => {
    const id = ++sequence;
    pending.set(id, { resolve, reject });
    socket.send(JSON.stringify({ id, method, params }));
  });
  const evaluate = async expression => {
    const result = await call('Runtime.evaluate', { expression, awaitPromise: true, returnByValue: true });
    if (result.exceptionDetails) throw new Error(JSON.stringify(result.exceptionDetails));
    return result.result.value;
  };
  await call('Emulation.setDeviceMetricsOverride', { width: 1440, height: 1100, deviceScaleFactor: 1, mobile: false });
  await call('Page.navigate', { url: 'http://127.0.0.1:5177/' });
  let ready = false;
  for (let attempt = 0; attempt < 80; attempt++) {
    ready = await evaluate("typeof state !== 'undefined' && state.lectures.some(item => item.path === 'M07/SQL-SELECT/lecture.md')");
    if (ready) break;
    await new Promise(resolve => setTimeout(resolve, 250));
  }
  if (!ready) throw new Error('Лекция 54 не найдена во вьюере');
  await evaluate("openLecture(state.lectures.find(item => item.path === 'M07/SQL-SELECT/lecture.md').id)");
  const report = await evaluate(`({
    title: document.querySelector('#lectureTitle').textContent,
    status: document.querySelector('#statusText').textContent,
    diagrams: document.querySelectorAll('#markdownContent svg').length,
    errors: [...document.querySelectorAll('.diagram-error')].map(node => node.textContent),
    tables: document.querySelectorAll('#markdownContent table').length,
    textLength: document.querySelector('#markdownContent').textContent.length,
    materials: [...document.querySelectorAll('#materialLinks button')].map(node => node.textContent)
  })`);
  const screenshot = await call('Page.captureScreenshot', { format: 'png' });
  await fs.writeFile(path.join(runDir, 'viewer-preview.png'), Buffer.from(screenshot.data, 'base64'));
  await evaluate("document.querySelector('#markdownContent svg')?.scrollIntoView({block: 'center'})");
  const diagram = await call('Page.captureScreenshot', { format: 'png' });
  await fs.writeFile(path.join(runDir, 'viewer-diagram.png'), Buffer.from(diagram.data, 'base64'));
  report.materialChecks = await evaluate(`(async () => {
    const lecture = state.lectures.find(item => item.path === 'M07/SQL-SELECT/lecture.md');
    const checks = [];
    for (const suffix of ['exercises.md', 'answers.md', 'sources.md', 'project/task.md']) {
      const material = lecture.materials.find(item => item.path.endsWith('/' + suffix)) ||
        { id: btoa(lecture.folder + '/' + suffix).replaceAll('+', '-').replaceAll('/', '_').replace(/=+$/, '') };
      await openDocument(material.id, lecture.id);
      checks.push({ file: suffix, status: document.querySelector('#statusText').textContent,
        textLength: document.querySelector('#markdownContent').textContent.length });
    }
    await openLecture(lecture.id);
    return checks;
  })()`);
  await fs.writeFile(path.join(runDir, 'viewer-check.json'), JSON.stringify(report, null, 2));
  console.log(JSON.stringify(report));
  await call('Browser.close');
  if (report.status !== 'Готово' || report.diagrams < 1 || report.errors.length || report.tables < 3 ||
    report.materialChecks.some(item => item.status !== 'Готово' || item.textLength < 50)) process.exitCode = 1;
} finally {
  socket?.close();
  browser.kill();
}
