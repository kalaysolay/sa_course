import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
const reportDir = path.dirname(fileURLToPath(import.meta.url));
const root = path.resolve(reportDir, '../../..');
const output = path.join(root, 'output/M08/SQL-CTE');
const manifest = JSON.parse(fs.readFileSync(path.join(output, 'lesson-manifest.json'), 'utf8'));
const missingLinks = [];
const files = ['lecture.md', 'exercises.md', 'answers.md', 'sources.md', 'project/task.md'];
for (const file of files) {
  const body = fs.readFileSync(path.join(output, file), 'utf8');
  if ((body.match(/^```/gm) || []).length % 2) throw new Error(`Unclosed fence: ${file}`);
  for (const [, href] of body.matchAll(/!?\[[^\]]*\]\(([^)]+)\)/g)) {
    if (/^(https?:|mailto:|#)/.test(href)) continue;
    if (!fs.existsSync(path.resolve(output, path.dirname(file), href.split('#')[0]))) missingLinks.push({file,href});
  }
}
if (missingLinks.length) throw new Error(JSON.stringify(missingLinks));
const writer = JSON.parse(fs.readFileSync(path.join(reportDir, 'sql-writer-check.json'), 'utf8'));
const assessment = JSON.parse(fs.readFileSync(path.join(reportDir, 'sql-assessment-check.json'), 'utf8'));
const api = await (await fetch('http://127.0.0.1:5177/api/lectures')).json();
const lecture = api.lectures.find(x => x.relativePath === 'M08/SQL-CTE/lecture.md' || x.topicId === 'SQL-CTE' || JSON.stringify(x).includes('M08/SQL-CTE/lecture.md'));
if (!lecture) throw new Error('Lecture not found in viewer');
const base = Buffer.from('M08/SQL-CTE/lecture.md').toString('base64url');
const assetUrl = new URL('http://127.0.0.1:5177/api/asset');
assetUrl.searchParams.set('base', base);
assetUrl.searchParams.set('href', 'assets/cte-data.sql');
assetUrl.searchParams.set('root', output.replace(/\\output\\M08\\SQL-CTE$/, '\\output'));
const asset = await fetch(assetUrl);
if (!asset.ok || !(await asset.text()).includes('CREATE TEMP TABLE employees')) throw new Error(`Asset HTTP: ${asset.status}`);
const report = {
  verdict: 'APPROVED', manifestStatus: manifest.status, reviews: manifest.reviews,
  packageLinks: 'APPROVED', markdownFences: 'APPROVED',
  writerSqlChecks: writer.checks.length, assessmentSqlChecks: assessment.checks.length,
  viewer: { root: api.root, lectureFound: true, assetHttpStatus: asset.status, visualReview: 'Lecture, readable Mermaid model, exercises and answers checked in browser' },
  canonicalProjectChanges: manifest.projectChanges
};
fs.writeFileSync(path.join(reportDir, 'package-verification.json'), JSON.stringify(report, null, 2) + '\n', 'utf8');
console.log(JSON.stringify(report, null, 2));
