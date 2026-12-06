import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { validateBySchemaName, validateLectureHeading, validateLecturePackageFormat } from '../../../src/validation.mjs';

const here = path.dirname(fileURLToPath(import.meta.url));
const run = path.resolve(here, '..');
const root = path.resolve(run, '../..');
const brief = JSON.parse(fs.readFileSync(path.join(run, '01-brief/lesson-brief-final.json'), 'utf8'));
const passport = JSON.parse(fs.readFileSync(path.join(run, '00-input/topic-passport.json'), 'utf8'));
const lecture = fs.readFileSync(path.join(here, 'draft-v1.md'), 'utf8');
validateBySchemaName(root, 'lesson-brief.schema.json', brief);
validateLectureHeading(lecture, passport);
const issues = validateLecturePackageFormat(lecture, passport);
const links = [...lecture.matchAll(/\[[^\]]+\]\(([^)]+)\)/g)].map(m => m[1]);
const brokenLocalLinks = links.filter(link => !/^https?:\/\//.test(link) && !link.startsWith('#') && !fs.existsSync(path.resolve(here, link)));
if (brokenLocalLinks.length) issues.push({id:'FMT-LOCAL-LINK',severity:'major',links:brokenLocalLinks});
const report = {
  artifact: '03-lecture/draft-v1.md',
  verdict: issues.length ? 'REJECTED' : 'APPROVED',
  checks: {briefRequiredFields:true,lectureHeading:true,markdownPackageFormat:issues.length===0,localLinkIntegrity:brokenLocalLinks.length===0},
  characters: lecture.length,
  mermaidBlocks: (lecture.match(/^```mermaid/gm)||[]).length,
  publicLinks: links.filter(link=>/^https?:\/\//.test(link)),
  issues,
  note: 'Детерминированные проверки. Семантическое ревью и визуальная проверка схем выполняются далее отдельной стадией.'
};
fs.writeFileSync(path.join(here,'pre-review-checks.json'), JSON.stringify(report,null,2)+'\n', 'utf8');
console.log(JSON.stringify(report,null,2));
if(issues.length) process.exitCode=1;
