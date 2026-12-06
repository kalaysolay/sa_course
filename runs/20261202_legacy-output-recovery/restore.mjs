import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';
import { Orchestrator } from '../../src/orchestrator.mjs';

const root='D:/Projects/sa_course';
const legacy='C:/Users/homepc/Documents/Курс системный аналитик/BASA_Course';
const selected=['M06/INT-API-DESIGN','M07/DB-INTRO','M07/DB-RELATIONAL','M07/DB-STRUCTURE','M07/DB-PSQL'];
const read=p=>fs.readFileSync(p,'utf8').replaceAll('\r\n','\n');
const json=p=>JSON.parse(read(p));
const write=(p,t)=>fs.writeFileSync(p,t,'utf8');
const writeJson=(p,d)=>write(p,JSON.stringify(d,null,2)+'\n');
const sha=p=>crypto.createHash('sha256').update(fs.readFileSync(p)).digest('hex');
const files=d=>fs.readdirSync(d,{withFileTypes:true}).flatMap(e=>e.isDirectory()?files(path.join(d,e.name)):[path.join(d,e.name)]);
const changes=[];
const publisher=new Orchestrator(root);
for(const rel of selected){
  const from=path.join(legacy,'output',rel),to=path.join(root,'output',rel);
  if(fs.existsSync(to))throw new Error(`Destination already exists: ${to}`);
  fs.mkdirSync(path.dirname(to),{recursive:true});
  fs.cpSync(from,to,{recursive:true,errorOnExist:true,force:false});
  const manifest=json(path.join(to,'lesson-manifest.json'));
  const fix=(file,transform,reason)=>{
    const p=path.join(to,file),original=read(p),updated=transform(original);
    if(original!==updated){write(p,updated);changes.push({package:rel,file,reason});}
  };
  if(manifest.topicId==='INT-API-DESIGN'){
    const originalAssessment=path.join(legacy,'runs',manifest.runId,'04-assessment/draft-v1.json');
    const assessment=json(originalAssessment);
    fs.copyFileSync(originalAssessment,path.join(to,'assessment.json'));
    manifest.files.assessment='assessment.json';
    let exercises='# Упражнения к лекции 42. Проектирование API и взаимодействия приложений\n\nИспользуйте только обезличенные учебные данные. Полные формулировки и критерии восстановлены из исходного набора заданий; ответы находятся в [answers.md](answers.md).\n';
    let answers='# Ответы и критерии к лекции 42\n';
    for(const [category,title] of [['knowledge','Вопросы на понимание'],['application','Задания на применение'],['project_case','Проектное задание']]){
      exercises+=`\n## ${title}\n`;
      answers+=`\n## ${title}\n`;
      for(const item of assessment.items.filter(i=>i.category===category)){
        exercises+=`\n### ${item.id}\n\n${item.prompt}\n`;
        if(item.deliverable)exercises+=`\nФормат результата: ${item.deliverable}\n`;
        answers+=`\n### ${item.id}\n\n${item.expectedResult}\n`;
        if(item.observableCriteria)answers+='\nКритерии зачёта:\n\n'+item.observableCriteria.map(c=>`- ${c}`).join('\n')+'\n';
      }
    }
    const rubric=assessment.projectRubric;
    let scale=`\n## Оценивание проектной части\n\nМаксимум — ${rubric.maxPoints} баллов; проходной результат — ${rubric.passThreshold}.\n\n`;
    scale+=Object.entries(rubric.sectionScale).map(([score,meaning])=>`- ${score}: ${meaning}.`).join('\n');
    scale+='\n\n| Раздел | Баллы | Полный результат |\n| --- | --- | --- |\n';
    scale+=rubric.sections.map(s=>`| ${s.title} | ${s.maxPoints} | ${s.fullCredit} |`).join('\n');
    scale+='\n\n'+rubric.mustPassRule+' Обязательные разделы: '+rubric.sections.filter(s=>rubric.mustPassSections.includes(s.id)).map(s=>s.title).join('; ')+'.\n';
    write(path.join(to,'exercises.md'),exercises+scale);
    write(path.join(to,'answers.md'),answers+scale);
    changes.push({package:rel,file:'exercises.md, answers.md, assessment.json',reason:'Восстановлены все 14 полных заданий, наблюдаемые критерии и 8 разделов rubric из оригинального assessment; убрана зависимость от отсутствующего draft-v1.json.'});
    fix('project/task.md',t=>t.replace('Используйте `api-contract.md` и `integration-checklist.md`','Используйте [образец API-контракта](solution/api-contract.md) и [чек-лист интеграций](solution/integration-checklist.md)').replace('по rubric `INT-API-DESIGN-P1`','по [критериям INT-API-DESIGN-P1](../exercises.md#оценивание-проектной-части)'), 'Ссылки на образцы и rubric ведут к файлам внутри пакета.');
    fix('lecture.md',t=>t.replace('Их канонические версии создаются и проходят review на этапе 08.','Их канонические версии уже существуют в проекте; учебные образцы находятся в папке `project/solution/` этого пакета.'),'Убран служебный этап генератора из текста лекции.');
  }
  if(manifest.topicId==='DB-STRUCTURE'){
    for(const f of files(to).filter(f=>f.endsWith('.md'))){
      fix(path.relative(to,f),t=>t.replaceAll('https://www.postgresql.org/docs/current/','https://www.postgresql.org/docs/18/'),'Ссылки PostgreSQL закреплены за проверенной версией 18.');
    }
    fix('lecture.md',t=>t
      .replace('[Лекция 44 «Реляционные базы данных»](../../../output/M07/DB-RELATIONAL/lecture.md)','Лекция 44 «Реляционные базы данных» (`output/M07/DB-RELATIONAL/lecture.md` в репозитории курса)')
      .replace('[Подтверждённые факты проекта Compliance](../../../project/compliance/facts.md)','Подтверждённые факты проекта Compliance (`project/compliance/facts.md` в репозитории курса)')
      .replace('[Требования к данным Compliance](../../../project/compliance/data/database-requirements.md)','Требования к данным Compliance (`project/compliance/data/database-requirements.md` в репозитории курса)')
      .replace('Важно проговорить различие общего понятия базы данных и конкретной PostgreSQL-терминологии; продуктовая специфика должна быть названа явно.','Общее понятие базы данных отличается от терминологии конкретного продукта.')
      .replace('Начнём с верхней части схемы: сервер или экземпляр СУБД как работающая программная система, принимающая подключения и управляющая ресурсами; оговорка, что слово «экземпляр» в командах может использоваться неодинаково.','Начнём с верхней части схемы — работающего сервера PostgreSQL.')
      .replace('Следующий непривычный уровень — кластер PostgreSQL как совокупность баз данных, которой управляет один сервер PostgreSQL; это не обязательно распределённый кластер из нескольких машин.','Следующий уровень — кластер PostgreSQL: совокупность баз данных, которой управляет один сервер PostgreSQL. Это не обязательно распределённый кластер из нескольких машин.')
      .replace('Теперь разберём база данных как логический контейнер и выбранная при подключении область работы; одно подключение PostgreSQL работает с одной выбранной базой.','База данных задаёт логическую область работы, выбранную при подключении.')
      .replace('Здесь схема как пространство имён внутри базы данных, которое группирует именованные объекты и помогает избегать конфликтов имён.','Здесь схема — пространство имён внутри базы данных. Она группирует именованные объекты и помогает избегать конфликтов имён.')
      .replace('Здесь появляется квалифицированное имя schema.object и отличие выбора базы при подключении от выбора или поиска схемы внутри базы.','Имя `schema.object` называют квалифицированным: оно уточняет объект внутри уже выбранной базы.')
      .replace('Поэтому нужно понять неполное имя объекта и идея пути поиска схем на уровне интуиции; public объяснить как имя часто существующей схемы, а не как признак публичного доступа.','Такое неполное имя разрешается через путь поиска схем. При этом имя схемы `public` не означает публичный доступ.')
      .replace('В рамках нашей карты таблица как один из объектов схемы; строки и столбцы показать только как предварительный ориентир перед отдельным уроком DB-TABLES.','На нашей карте таблица — один из объектов схемы. Её строки и столбцы пока служат предварительным ориентиром перед отдельным уроком DB-TABLES.')
      .replace('Кроме таблиц, важно отметить существование других объектов схемы — например, представлений, последовательностей и функций — без детального разбора их устройства.','Кроме таблиц, схема содержит другие виды объектов: например, представления, последовательности и функции.')
      .replace('Это системные каталоги и служебные схемы как часть структуры, которую новичок должен уметь узнавать, но не должен изменять без понимания.','Среди них — системные каталоги и служебные схемы. Их полезно узнавать, а назначение нужно выяснить до любых изменений.'),
      'Исправлены три run-relative ссылки и редакторские фразы, оставшиеся в учебном тексте из задания автору.');
  }
  if(manifest.topicId==='DB-PSQL'){
    manifest.files.projectTask='project/task.md';
    const runDir=path.join(legacy,'runs',manifest.runId);
    const metrics=publisher.payloadMetrics(runDir);
    metrics.reconstruction={date:'2026-12-02',sourceRun:runDir.replaceAll('\\','/'),note:'Пересчитано из сохранившегося исходного run; это не учёт токенов текущего восстановления.'};
    writeJson(path.join(to,'payload-metrics.json'),metrics);
    changes.push({package:rel,file:'lesson-manifest.json, payload-metrics.json',reason:'Добавлено существующее учебное задание в manifest; отсутствующие метрики пересчитаны штатной функцией по исходному run.'});
    fix('lecture.md',t=>t.replace('Создание таблиц начнётся в следующей теме.','В следующей теме начнём разбирать устройство таблиц; команды создания таблиц появятся позже в продвинутом модуле.'),'Мостик к DB-TABLES приведён в соответствие с curriculum.');
  }
  const evidence={
    'INT-API-DESIGN':[
      ['RFC 9110 §9.2.2','https://www.rfc-editor.org/rfc/rfc9110.html#section-9.2.2','Идемпотентность относится к эффекту повторения; автоматический повтор требует известных безопасных условий.'],
      ['AWS Builders Library: Making retries safe with idempotent APIs','https://aws.amazon.com/builders-library/making-retries-safe-with-idempotent-APIs/','Ключ намерения, повтор после неопределённого исхода, несовпадение параметров и ограниченный срок хранения ключа.']
    ],
    'DB-INTRO':[['PostgreSQL 18: Architectural Fundamentals','https://www.postgresql.org/docs/18/tutorial-arch.html','Клиент, сервер СУБД и хранимые данные — разные участники.']],
    'DB-RELATIONAL':[['PostgreSQL 18: Concepts','https://www.postgresql.org/docs/18/tutorial-concepts.html','Реляционная СУБД управляет отношениями; таблицы содержат однотипные строки с общей структурой.']],
    'DB-STRUCTURE':[
      ['PostgreSQL 18: Architectural Fundamentals','https://www.postgresql.org/docs/18/tutorial-arch.html','Роли клиента и сервера.'],
      ['PostgreSQL 18: Creating a Database Cluster','https://www.postgresql.org/docs/18/creating-cluster.html','Кластер — совокупность баз под управлением одного экземпляра сервера.'],
      ['PostgreSQL 18: Schemas','https://www.postgresql.org/docs/18/ddl-schemas.html','Одно подключение выбирает одну базу; схемы содержат именованные объекты; имена и разрешения различаются.'],
      ['PostgreSQL 18: psql','https://www.postgresql.org/docs/18/app-psql.html','Параметры подключения.'],
      ['PostgreSQL 18: System Catalogs Overview','https://www.postgresql.org/docs/18/catalogs-overview.html','Системные каталоги и объекты на уровне базы и кластера.']
    ],
    'DB-PSQL':[
      ['PostgreSQL 18: psql','https://www.postgresql.org/docs/18/app-psql.html','Флаги -h/-p/-U/-d/-W/-X; метакоманды, буфер, приглашение и выход.'],
      ['PostgreSQL 18: Database Connection Control Functions','https://www.postgresql.org/docs/18/libpq-connect.html','Параметры соединения, локальный адрес и настройки TLS.'],
      ['PostgreSQL 18: System Information Functions','https://www.postgresql.org/docs/18/functions-info.html','current_database, current_user, inet_server_addr/port и version.']
    ]
  }[manifest.topicId];
  const intro='## Проверка при восстановлении — 02.12.2026\n\nНиже сохранена история источников исходного запуска. Ограничения внешнего поиска относятся к тому запуску; с 11.11.2026 внешнее исследование разрешено. При восстановлении первичные материалы проверены заново. Учебные имена и решения Compliance не становятся подтверждённой production-спецификацией. Исторические пути `00-input/` и `01-brief/` обозначают материалы исходного run, а не обязательные файлы пакета студента.\n\n';
  const appendix=intro+evidence.map(([title,url,claim])=>`- [${title}](${url}) — ${claim}`).join('\n')+'\n';
  fix('sources.md',t=>{const end=t.indexOf('\n');return t.slice(0,end+1)+'\n'+appendix+t.slice(end+1);},'Добавлена отдельная карта повторной проверки первичных источников, историческая политика источников отделена от текущей.');
  if(['DB-INTRO','DB-RELATIONAL'].includes(manifest.topicId)){
    fix('lecture.md',t=>t.replace('а внешний поиск запрещён паспортом урока.','а при исходном выпуске внешний поиск был запрещён паспортом. При восстановлении 02.12.2026 базовые положения дополнительно сверены с официальной документацией; ссылки приведены в `sources.md`.'),'Историческое ограничение источников не выдано за текущий запрет.');
  }
  const canon=(manifest.projectChanges||[]).filter(f=>f.endsWith('.md')).map(f=>{
    const sample=path.join(to,'project/solution',path.basename(f));
    if(read(sample)!==read(path.join(root,f)))throw new Error(`Canonical content conflict: ${f}`);
    return {path:f,status:'already_present_identical_after_newline_normalization',sha256:sha(path.join(root,f))};
  });
  const review={date:'2026-12-02',topicId:manifest.topicId,decision:'ACCEPTED_AFTER_REPAIRS',
    basis:'Проверены учебное содержание, переходы между темами, задания и ответы, критерии оценки, первичные источники, соответствие существующим каноническим артефактам и комплектность пакета.',
    sourcePackage:from.replaceAll('\\','/'),originalRunId:manifest.runId,
    fixes:changes.filter(c=>c.package===rel),canonicalArtifacts:canon,canonicalProjectChanged:false,
    sourceEvidence:evidence.map(([title,url,supports])=>({title,url,supports,verifiedOn:'2026-12-02'})),
    limitations:manifest.topicId==='DB-PSQL'?['Живой PostgreSQL-стенд не предоставлен; подключение и реквизиты из лекции остаются учебными примерами.']:['Учебные решения и открытые вопросы Compliance требуют подтверждения владельцев перед production-применением.']};
  writeJson(path.join(to,'recovery-review.json'),review);
  manifest.restoration={date:'2026-12-02',sourcePackage:from.replaceAll('\\','/'),qualityReview:'recovery-review.json',status:'locally_verified_tracker_pending',canonicalProjectChanged:false};
  writeJson(path.join(to,'lesson-manifest.json'),manifest);
}
writeJson(new URL('./changes.json',import.meta.url),changes);
console.log(JSON.stringify({restored:selected,changes:changes.length}));
