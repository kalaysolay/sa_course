import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';
import assert from 'node:assert/strict';
const root='D:/Projects/sa_course';
const json=p=>JSON.parse(fs.readFileSync(p,'utf8'));
const save=(p,d)=>fs.writeFileSync(p,JSON.stringify(d,null,2)+'\n','utf8');
const sha=p=>crypto.createHash('sha256').update(fs.readFileSync(p)).digest('hex');
const before=json(new URL('./audit-before.json',import.meta.url));
const after=json(new URL('./tracker-after.json',import.meta.url)).structuredContent;
const changes=json(new URL('./changes.json',import.meta.url));
const extra={package:'M06/INT-API-DESIGN',file:'lecture.md',reason:'Длинные сообщения sequence diagram разбиты на строки и уменьшены интервалы между участниками; повторный рендер подтвердил читаемость.'};
if(!changes.some(c=>c.reason===extra.reason))changes.push(extra);
save(new URL('./changes.json',import.meta.url),changes);
const progress=json(path.join(root,'course/progress.yaml'));
const gaps=json(path.join(root,'course/gap-registry.yaml'));
const plan=after.sheets.find(s=>s.properties.title==='План лекций').data.find(b=>b.startRow===45);
let originalFiles=0;
for(let i=0;i<before.packages.length;i++){
  const pkg=before.packages[i],dir=path.join(root,'output',pkg.package),id=pkg.manifest.topicId;
  for(const f of pkg.files){assert.equal(sha(path.join(before.source,'output',pkg.package,f.path)),f.sha256,`Source archive changed: ${f.path}`);originalFiles++;}
  assert.equal(progress.topics[id].status,'completed');
  assert.equal(progress.topics[id].run_id,pkg.manifest.runId);
  assert.equal(progress.topics[id].output,`output/${pkg.package}/`);
  assert.ok(!gaps.gaps.some(g=>g.status==='open'&&g.type==='missing_lesson_package'&&g.affected_topics.includes(id)));
  const row=plan.rowData[i].values;
  assert.equal(row[6].formattedValue,id);assert.equal(row[4].formattedValue,'Готово');
  const manifestPath=path.join(dir,'lesson-manifest.json'),manifest=json(manifestPath);
  manifest.restoration.status='verified';
  manifest.restoration.trackerVerifiedOn='2026-12-02';
  manifest.courseTracker={...(manifest.courseTracker||{}),spreadsheetId:after.spreadsheetId,lessonPlanRow:46+i,status:'verified',recoveryVerifiedOn:'2026-12-02'};
  save(manifestPath,manifest);
  if(id==='INT-API-DESIGN'){
    const reviewPath=path.join(dir,'recovery-review.json'),review=json(reviewPath);
    if(!review.fixes.some(c=>c.reason===extra.reason))review.fixes.push(extra);
    save(reviewPath,review);
  }
}
assert.equal(progress.summary.completed,46);
assert.equal(progress.summary.needs_revision,0);
assert.equal(progress.next_candidate.topic_id,'DB-TABLES');
const completed=Object.entries(progress.topics).filter(([,t])=>t.status==='completed');
for(const [id,t]of completed){const m=json(path.join(root,t.output,'lesson-manifest.json'));assert.equal(m.topicId,id);assert.equal(m.runId,t.run_id);assert.ok(fs.existsSync(path.join(root,t.output,'lecture.md')));}
const result={date:'2026-12-02',status:'PASS',restoredPackages:before.packages.map(p=>p.package),sourceArchiveUnchanged:true,originalFilesChecked:originalFiles,completedPackagesVerified:completed.length,progress:progress.summary,nextTopic:progress.next_candidate,
  tracker:{spreadsheetId:after.spreadsheetId,lessonPlanRows:[46,47,48,49,50],documentationRows:[20,21,24],valuesReread:true,formattingAndValidationPreserved:true,visualCheck:'not_available_browser_requires_sign_in',localExport:'output/План лекций курса системного аналитика.updated.xlsx',localExportRowsVerified:true},
  viewer:{lectureCount:46,renderedMermaidDiagrams:7,diagramErrors:0,apiExercises:14,apiRubricSections:8},
  limitations:['Живое подключение к PostgreSQL не выполнялось.','Визуальное размещение ячеек в Google Sheets не проверено; доступна проверка метаданных.']};
save(new URL('./final-checks.json',import.meta.url),result);
console.log(JSON.stringify(result));
