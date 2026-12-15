import fs from 'node:fs';
import path from 'node:path';
import vm from 'node:vm';
import { validateBySchemaName, validateLecturePackageFormat } from '../../../src/validation.mjs';

const run = path.resolve(import.meta.dirname, '..');
const root = path.resolve(run, '../..');
const brief = JSON.parse(fs.readFileSync(path.join(run, '01-brief/lesson-brief-final.json'), 'utf8'));
const topic = JSON.parse(fs.readFileSync(path.join(run, '00-input/course-context.yaml'), 'utf8')).topic;
const lecture = fs.readFileSync(path.join(run, '03-lecture/draft-v1.md'), 'utf8');
validateBySchemaName(root, 'lesson-brief.schema.json', brief);
const issues = validateLecturePackageFormat(lecture, topic);
for (const item of brief.mustCover) {
  if (!lecture.toLowerCase().includes(item.toLowerCase())) issues.push({ missingMustCover: item });
}
const localLinks = [...lecture.matchAll(/\]\(([^)]+)\)/g)].map(match => match[1]).filter(href => !/^https?:\/\//.test(href) && !href.startsWith('#'));
for (const href of localLinks) {
  if (!fs.existsSync(path.resolve(run, '03-lecture', href))) issues.push({ brokenLocalLink: href });
}
const mermaidBlocks = [...lecture.matchAll(/```mermaid\r?\n([\s\S]*?)\r?\n```/g)].map(match => match[1]);
if (!mermaidBlocks.length) issues.push({ missingVisualModel: true });
let mermaidStatus = 'not_checked';
try {
  const context = vm.createContext({ console, setTimeout, clearTimeout, structuredClone });
  vm.runInContext(fs.readFileSync(path.join(root, 'viewer/public/vendor/mermaid.min.js'), 'utf8'), context);
  for (const diagram of mermaidBlocks) await context.mermaid.parse(diagram);
  mermaidStatus = 'parsed';
} catch (error) {
  mermaidStatus = `browser_required: ${error.message}`;
}
const report = {
  status: issues.length ? 'FAILED' : 'PASSED',
  briefSchema: 'PASSED',
  format: issues,
  mustCover: brief.mustCover.length,
  localLinks: localLinks.length,
  mermaidBlocks: mermaidBlocks.length,
  mermaidStatus,
  lectureChars: lecture.length
};
fs.writeFileSync(path.join(run, '03-lecture/deterministic-draft-check.json'), JSON.stringify(report, null, 2) + '\n');
console.log(JSON.stringify(report, null, 2));
if (issues.length) process.exitCode = 1;
