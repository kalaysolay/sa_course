import fs from 'node:fs';
import path from 'node:path';
import assert from 'node:assert/strict';
import { fileURLToPath } from 'node:url';

const reportDir = path.dirname(fileURLToPath(import.meta.url));
const run = path.dirname(reportDir);
const root = path.resolve(run, '../..');
const output = path.join(root, 'output/M08/SQL-INSERT');
const readJson = file => JSON.parse(fs.readFileSync(file, 'utf8'));
const manifest = readJson(path.join(output, 'lesson-manifest.json'));
assert.equal(manifest.status, 'COMPLETED');
assert.deepEqual(manifest.projectChanges, []);
for (const name of ['content', 'learning', 'format', 'assessment']) {
  assert.equal(manifest.reviews[name], 'APPROVED', name);
}
const checkedFiles = [...Object.values(manifest.files), 'project/task.md'];
const localLinks = [];
for (const file of checkedFiles) {
  const body = fs.readFileSync(path.join(output, file), 'utf8');
  assert.equal((body.match(/^```/gm) || []).length % 2, 0, `Markdown fence: ${file}`);
  for (const [, href] of body.matchAll(/!?\[[^\]]*\]\(([^)]+)\)/g)) {
    if (/^(https?:|mailto:|#)/.test(href)) continue;
    const target = path.resolve(output, path.dirname(file), decodeURIComponent(href.split('#')[0]));
    assert.ok(target.startsWith(output + path.sep), `Link outside package: ${href}`);
    assert.ok(fs.existsSync(target), `Missing local link: ${file}: ${href}`);
    localLinks.push({ file, href });
  }
}
assert.equal(fs.readFileSync(path.join(output, 'lecture.md'), 'utf8'), fs.readFileSync(path.join(run, '03-lecture/final.md'), 'utf8'));
assert.equal(fs.readFileSync(path.join(output, 'assets/insert-lab.sql'), 'utf8'), fs.readFileSync(path.join(run, '03-lecture/assets/insert-lab.sql'), 'utf8'));
const brief = readJson(path.join(run, '01-brief/lesson-brief-final.json'));
const assessment = readJson(path.join(run, '04-assessment/draft.json'));
const coverage = Object.fromEntries(brief.learningOutcomes.map(lo => [lo.id, assessment.items.filter(item => item.learningOutcomes.includes(lo.id)).map(item => item.id)]));
assert.ok(Object.values(coverage).every(items => items.length > 0));
assert.equal(assessment.items.length, 9);
assert.ok(assessment.items.some(item => item.type === 'project_case'));
const api = await (await fetch('http://127.0.0.1:5177/api/lectures')).json();
assert.equal(path.resolve(api.root), path.resolve(root, 'output'));
const lecture = api.lectures.find(item => item.path === 'M08/SQL-INSERT/lecture.md');
assert.ok(lecture, 'Lesson must be listed in viewer');
assert.equal(lecture.order, 69);
const assetUrl = new URL('http://127.0.0.1:5177/api/asset');
assetUrl.searchParams.set('base', lecture.id);
assetUrl.searchParams.set('href', 'assets/insert-lab.sql');
assetUrl.searchParams.set('root', api.root);
const asset = await fetch(assetUrl);
assert.equal(asset.status, 200);
assert.equal(await asset.text(), fs.readFileSync(path.join(output, 'assets/insert-lab.sql'), 'utf8'));
const report = { status: 'PASS', manifest: manifest.status, reviews: manifest.reviews, checkedFiles, localLinks, assessmentItems: assessment.items.length, coverage, canonicalChanges: manifest.projectChanges, viewer: { root: api.root, lectureFound: true, sqlAssetHttp: asset.status } };
fs.writeFileSync(path.join(reportDir, 'package-verification.json'), JSON.stringify(report, null, 2) + '\n', 'utf8');
console.log(JSON.stringify(report, null, 2));
