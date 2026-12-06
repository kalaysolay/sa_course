import fs from 'node:fs';
import path from 'node:path';
const root='D:/Projects/sa_course';
const jobs=[['INT-FILES','20261201T202837Z_INT-FILES_48f4c6','20261126T170743Z_INT-FILES_b6364b'],['INT-SOAP','20261201T202838Z_INT-SOAP_f60769','20261126T150111Z_INT-SOAP_c11ffb']];
const evidence={verifiedOn:'2026-12-02',sources:[
 {id:'SRC-OASIS-WSS11',title:'OASIS SOAP Message Security 1.1',url:'https://docs.oasis-open.org/wss/v1.1/wss-v1.1-spec-os-SOAPMessageSecurity.pdf',supports:'Разделы Introduction и Goals: целостность и конфиденциальность SOAP-сообщений, привязка security tokens; профили не сводятся к единственному типу токена. Это уровень сообщения, не замена TLS и не гарантия авторизации или однократного бизнес-эффекта.'},
 {id:'SRC-OWASP-WEB-SERVICE-SECURITY',title:'OWASP Web Service Security Cheat Sheet',url:'https://cheatsheetseries.owasp.org/cheatsheets/Web_Service_Security_Cheat_Sheet.html',supports:'Разделы Transport Confidentiality, Server Authentication, Message Integrity/Confidentiality, Authorization: TLS и проверка сертификата, отдельные свойства защиты сообщения и право вызова. Требования к ротации и реакции на сбой в кейсе согласуются сторонами, не являются готовой конфигурацией.'},
 {id:'SRC-OWASP-FILE-UPLOAD',title:'OWASP File Upload Cheat Sheet',url:'https://cheatsheetseries.owasp.org/cheatsheets/File_Upload_Cheat_Sheet.html',supports:'File Storage Location, User Permissions, Filesystem Permissions, Upload and Download Limits: ограничение доступа и размеров, изоляция хранения, недоверенный вход. Руководство про загрузку файлов; перенос этих принципов на SFTP-каталоги является явно обозначенным проектным выводом, не стандартом SFTP.'},
 {id:'SRC-OWASP-LOGGING',title:'OWASP Logging Cheat Sheet',url:'https://cheatsheetseries.owasp.org/cheatsheets/Logging_Cheat_Sheet.html',supports:'Event attributes, Data to exclude, Protection, Monitoring of events: идентификатор взаимодействия, события и причины, исключение/маскирование токенов, паролей и чувствительного содержимого, контроль доступа и процесс мониторинга.'}
]};
for(const [id,runId,previousRun] of jobs){
 const dir=path.join(root,'runs',runId),input=path.join(dir,'00-input');
 fs.cpSync(path.join(root,'output/M06',id),path.join(input,'previous-package'),{recursive:true,errorOnExist:true,force:false});
 fs.copyFileSync(path.join(root,'runs',previousRun,'01-brief/lesson-brief-final.json'),path.join(input,'previous-brief.json'));
 fs.copyFileSync(path.join(root,'runs',previousRun,'04-assessment/draft.json'),path.join(input,'previous-assessment.json'));
 fs.writeFileSync(path.join(input,'enrichment-evidence.json'),JSON.stringify(evidence,null,2)+'\n','utf8');
 const request={topicId:id,date:'2026-12-02',kind:'targeted_enrichment',previousRunId:previousRun,
  userRequest:'Дополнить FILES и SOAP сильными фрагментами старых уроков. Сохранить действующие примеры и техническую точность; не делать полный rewrite.',
  scope:id==='INT-FILES'?[
   'Добавить связное объяснение landing/архив/quarantine и состояния пакета на существующем кейсе screening-42.',
   'Согласовать состояние обработки, последний применённый выпуск, дубль и повторную попытку. Не превращать APPLIED в неприменённый или REJECTED в автоматически APPLIED.',
   'Разбор quarantine: ответственный, срок реакции, временные и содержательные ошибки, контролируемый replay, исправленный batch и восстановление снимком. Сохранить sequence/batchId исходного кейса.',
   'Безопасность хранения, доступа к архиву и quarantine, секреты и маскирование журналов. Без команд SFTP и юридических сроков.',
   'Добавить assets/file-exchange-contract.md: заполненный образец текущего учебного обмена, разделяя согласованные условия примера и открытые вопросы. Ссылки на существующие CSV/ready.json, не второй конфликтующий пример.',
   'Добавить 2 задания и ответы на новые навыки, всего 9, с LO и наблюдаемыми критериями.'
  ]:[
   'Сохранить GetEmployeeStatus, SOAP 1.1 и полный текущий разбор XSD/WSDL.',
   'Добавить понятное различие защиты канала TLS и защиты сообщения, назначения SOAP Header и WS-Security. Основной контракт не объявлять использующим WS-Security; возможное расширение согласуется отдельно.',
   'Не выдавать подпись за шифрование, авторизацию, защиту от всех повторов или идемпотентность. Разделить сертификат TLS, клиентскую аутентификацию и ключ подписи; ротацию дать как вопросы владельцам.',
   'Вставить компактный чек-лист аналитика из 10 пунктов: версии, среды, операция/поля, namespace/imports, безопасность/ротация, исходы, таймауты/повторы, журналы, негативные примеры, совместимость/владельцы.',
   'Добавить assets/soap-integration-card.md: заполненный образец текущего кадрового вызова с явными открытыми вопросами безопасности и эксплуатации; не production-конфигурация.',
   'Добавить 2 задания с ответами и наблюдаемыми критериями. При необходимости новый LO-5 для оценки безопасности и готовности контракта; обновить brief и assessment согласованно. Исключение WS-* из старого brief относится к предыдущей редакции и отменено текущим запросом в узкой части.'
  ],
  primaryEvidence:'00-input/enrichment-evidence.json',
  baseline:'00-input/previous-package',
  authorArchive:'C:/Users/homepc/Documents/Курс системный аналитик/BASA_Course/output/M06/'+id,
  constraints:['Писать только в своём новом run. Не менять curriculum, canonical project, output и Google Sheets.','Сначала план/research по 01-plan-research, затем writer по 02-writer; сообщить о готовности. Assessment только после отдельного подтверждения ревью.','Следовать docs/lean-production-contract.md, skills/revise-lesson и роли автора. Дополнение явно разрешено пользователем независимо от прежних minor/suggestion.']};
 fs.writeFileSync(path.join(input,'revision-request.json'),JSON.stringify(request,null,2)+'\n','utf8');
}
console.log(jobs.map(([id,runId])=>({id,runId})));
