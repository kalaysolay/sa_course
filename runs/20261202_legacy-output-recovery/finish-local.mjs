import fs from 'node:fs';
import path from 'node:path';
import {loadCurriculum} from '../../src/curriculum.mjs';
import {loadProgress,recomputeProgress,setTopicStatus} from '../../src/progress.mjs';
const root='D:/Projects/sa_course';
const read=p=>fs.readFileSync(p,'utf8');
const json=p=>JSON.parse(read(p));
const save=(p,d)=>fs.writeFileSync(p,JSON.stringify(d,null,2)+'\n','utf8');
const audit=json(new URL('./audit-before.json',import.meta.url));
const changes=json(new URL('./changes.json',import.meta.url));
if(!process.argv.includes('--state')){
  for(const pkg of audit.packages){
    const dir=path.join(root,'output',pkg.package),p=path.join(dir,'lecture.md');
    let t=read(p),updated=t.replaceAll('flowchart LR','flowchart TB');
    if(pkg.manifest.topicId==='DB-INTRO')updated=updated.replace('Синие в воображении стрелки вправо можно читать как путь команды на запись, а обратные — как результат.','Стрелки от пользователя к базе показывают путь команды на запись, а обратные — возвращение результата.');
    if(pkg.manifest.topicId==='DB-STRUCTURE')updated=updated
      .replace('Слева показан контекст подключения.','Верхняя часть показывает контекст подключения.')
      .replace('Справа показана логическая вложенность уже внутри выбранной базы:','Ниже показана логическая вложенность внутри выбранной базы:')
      .replace('Теперь вернёмся к левой части Mermaid-схемы.','Теперь вернёмся к началу Mermaid-схемы.');
    if(updated!==t){
      fs.writeFileSync(p,updated,'utf8');
      const change={package:pkg.package,file:'lecture.md',reason:'Схемы перестроены сверху вниз для читаемости; пояснения направления приведены в соответствие с рисунком.'};
      changes.push(change);
      const reviewPath=path.join(dir,'recovery-review.json'),review=json(reviewPath);review.fixes.push(change);save(reviewPath,review);
    }
  }
  save(new URL('./changes.json',import.meta.url),changes);
}else{
  const progress=loadProgress(root);
  const restoredOn=new Date().toISOString();
  for(const pkg of audit.packages){
    const id=pkg.manifest.topicId;
    setTopicStatus(progress,id,'completed',{
      output:`output/${pkg.package}/`,run_id:pkg.manifest.runId,
      restored_on:'2026-12-02',recovery_report:'course/legacy-output-recovery-2026-12-02.md',
      note:'Пакет восстановлен из найденного авторского архива 02.12.2026 после проверки содержания, заданий, источников, ссылок и отображения. Исправления отражены в recovery-review.json.'
    });
  }
  recomputeProgress(root,loadCurriculum(root),progress);
  const gapPath=path.join(root,'course/gap-registry.yaml'),gaps=json(gapPath);
  const ids=new Set(audit.packages.map(p=>p.manifest.topicId));
  for(const gap of gaps.gaps)if(gap.type==='missing_lesson_package'&&gap.affected_topics.some(id=>ids.has(id))){
    gap.status='resolved';gap.resolved_at=restoredOn;
    gap.resolution='02.12.2026: пакет найден в авторском архиве, проверен, исправлен и восстановлен; см. course/legacy-output-recovery-2026-12-02.md.';
  }
  save(gapPath,gaps);
  const registryPath=path.join(root,'references/source-registry.yaml'),registry=json(registryPath);
  for(const source of registry.sources)if(source.id.startsWith('SRC-POSTGRESQL-')){
    if(source.location?.url?.includes('/docs/current/')){
      source.location.url=source.location.url.replace('/docs/current/','/docs/18/');source.verified_at='2026-12-02';
    }
  }
  const additions=[
    ['SRC-POSTGRESQL-CONCEPTS','PostgreSQL 18 — Concepts','PostgreSQL Global Development Group','https://www.postgresql.org/docs/18/tutorial-concepts.html'],
    ['SRC-POSTGRESQL-LIBPQ-CONNECT','PostgreSQL 18 — Database Connection Control Functions','PostgreSQL Global Development Group','https://www.postgresql.org/docs/18/libpq-connect.html'],
    ['SRC-POSTGRESQL-FUNCTIONS-INFO','PostgreSQL 18 — System Information Functions and Operators','PostgreSQL Global Development Group','https://www.postgresql.org/docs/18/functions-info.html'],
    ['SRC-RFC9110-IDEMPOTENCY','RFC 9110 §9.2.2 — Idempotent Methods','IETF','https://www.rfc-editor.org/rfc/rfc9110.html#section-9.2.2'],
    ['SRC-AWS-IDEMPOTENT-APIS','Making retries safe with idempotent APIs','Amazon Web Services','https://aws.amazon.com/builders-library/making-retries-safe-with-idempotent-APIs/']
  ];
  for(const [id,title,publisher,url] of additions)if(!registry.sources.some(s=>s.id===id))registry.sources.push({id,type:'official_documentation',title,publisher,availability:'available',location:{type:'web_url',url},verified_at:'2026-12-02',notes:'Повторная проверка при восстановлении INT-API-DESIGN и первых четырёх уроков M07; карта утверждений — sources.md соответствующего пакета.'});
  save(registryPath,registry);
  const historical=path.join(root,'course/state-reconciliation-2026-11-11.md');
  let t=read(historical);
  if(!t.includes('legacy-output-recovery-2026-12-02.md')){
    const first=t.indexOf('\n');
    t=t.slice(0,first+1)+'\n> Обновление 02.12.2026: пакеты 42–46 найдены в авторском архиве и восстановлены после проверки. Текущее состояние: 46/98 готово; следующая тема — 47 DB-TABLES. [Отчёт восстановления](legacy-output-recovery-2026-12-02.md). Цифры ниже описывают историческую сверку 11.11.2026.\n'+t.slice(first+1);
    fs.writeFileSync(historical,t,'utf8');
  }
  console.log(JSON.stringify({summary:progress.summary,next:progress.next_candidate,gapsResolved:gaps.gaps.filter(g=>g.type==='missing_lesson_package'&&g.affected_topics.some(id=>ids.has(id))).map(g=>g.id)}));
}
