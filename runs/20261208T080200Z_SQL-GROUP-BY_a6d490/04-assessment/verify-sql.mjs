import fs from 'node:fs';
import { spawnSync } from 'node:child_process';
const run = new URL('../', import.meta.url);
const assessment = JSON.parse(fs.readFileSync(new URL('04-assessment/draft.json', run), 'utf8'));
const setup = fs.readFileSync(new URL('03-lecture/assets/group-by-data.md', run), 'utf8').match(/```sql\s*([\s\S]*?)```/)[1];
const cases = assessment.items.filter(item => item.sql).map(item => ({id:item.id, sql:item.sql, expected:item.expectedRows}));
cases.push({id:'Q6-empty',sql:"SELECT status, COUNT(*) FROM checks WHERE check_id < 0 GROUP BY status ORDER BY status;",expected:[]});
cases.push({id:'Q7-id',sql:'SELECT status, check_id, COUNT(*) FROM checks GROUP BY status, check_id ORDER BY status, check_id;',expected:[['closed',106,1],['closed',107,1],['closed',108,1],['in_review',103,1],['in_review',104,1],['in_review',105,1],['new',101,1],['new',102,1]]});
cases.unshift({id:'Q3',sql:'SELECT DISTINCT status FROM checks ORDER BY status;',expected:[['closed'],['in_review'],['new']]});
let script = '\\pset null NULL\nBEGIN;\n' + setup + '\n';
for (const c of cases) script += `SELECT '__CASE_${c.id}';\n${c.sql}\n`;
script += "SELECT '__END';\nROLLBACK;\n";
const proc = spawnSync('docker',['exec','-i','-u','postgres','analystgym-pg','psql','-X','-qAt','-U','postgres','-d','postgres','-v','ON_ERROR_STOP=1'],{input:script,encoding:'utf8'});
if(proc.status !== 0) throw new Error(proc.stderr || proc.stdout);
const lines=proc.stdout.trim().split(/\r?\n/); const findings=[];
for(let i=0;i<cases.length;i++){
  const c=cases[i], start=lines.indexOf(`__CASE_${c.id}`)+1, next=lines.findIndex((line,index)=>index>=start && (line.startsWith('__CASE_')||line==='__END'));
  const actual=lines.slice(start,next).filter(Boolean).map(line=>line.split('|').map(v=>v==='NULL'?null:/^-?\d+(\.\d+)?$/.test(v)?Number(v):v));
  const ok=JSON.stringify(actual)===JSON.stringify(c.expected); findings.push({id:c.id,pass:ok,actual,expected:c.expected});
}
console.log(JSON.stringify({transaction:'BEGIN/ROLLBACK; TEMP checks only',cases:findings},null,2));
if(findings.some(item=>!item.pass))process.exitCode=1;
