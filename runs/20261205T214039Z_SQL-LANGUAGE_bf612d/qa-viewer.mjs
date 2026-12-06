import fs from 'node:fs/promises';
import path from 'node:path';
import { spawn } from 'node:child_process';

// Проверка готового пакета в настоящем браузерном рендерере вьюера.
const runDir = path.dirname(new URL(import.meta.url).pathname.replace(/^\/(\w:)/, '$1'));
const browser = spawn('C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe', [
  '--headless=new', '--disable-gpu', '--no-first-run', '--no-default-browser-check',
  '--remote-debugging-port=9337', `--user-data-dir=${path.join(runDir, 'qa-browser-profile')}`, 'about:blank'
], { windowsHide: true, stdio: 'ignore' });
let socket;
try {
  let tabs;
  for (let attempt = 0; attempt < 40; attempt++) {
    try { tabs = await (await fetch('http://127.0.0.1:9337/json/list')).json(); break; }
    catch { await new Promise(resolve => setTimeout(resolve, 250)); }
  }
  if (!tabs) throw new Error('Browser debugging endpoint unavailable');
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
  for (let attempt = 0; attempt < 60; attempt++) {
    const ready = await evaluate("typeof state !== 'undefined' && state.lectures.some(item => item.path === 'M07/SQL-LANGUAGE/lecture.md')");
    if (ready) break;
    await new Promise(resolve => setTimeout(resolve, 250));
  }
  await evaluate("openLecture(state.lectures.find(item => item.path === 'M07/SQL-LANGUAGE/lecture.md').id)");
  const report = await evaluate(`({
    title: document.querySelector('#lectureTitle').textContent,
    status: document.querySelector('#statusText').textContent,
    diagrams: document.querySelectorAll('#markdownContent svg').length,
    errors: [...document.querySelectorAll('.diagram-error')].map(node => node.textContent),
    tables: document.querySelectorAll('#markdownContent table').length,
    textLength: document.querySelector('#markdownContent').textContent.length
  })`);
  await fs.writeFile(path.join(runDir, 'viewer-check.json'), JSON.stringify(report, null, 2));
  const screenshot = await call('Page.captureScreenshot', { format: 'png' });
  await fs.writeFile(path.join(runDir, 'viewer-preview.png'), Buffer.from(screenshot.data, 'base64'));
  await evaluate("document.querySelector('#markdownContent svg')?.scrollIntoView({block: 'center'})");
  const diagram = await call('Page.captureScreenshot', { format: 'png' });
  await fs.writeFile(path.join(runDir, 'viewer-diagram.png'), Buffer.from(diagram.data, 'base64'));
  console.log(JSON.stringify(report));
  await call('Browser.close');
  if (report.status !== 'Готово' || report.diagrams < 1 || report.errors.length) process.exitCode = 1;
} finally {
  socket?.close();
  browser.kill();
}
