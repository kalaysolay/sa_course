import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';
const root = 'D:/Projects/sa_course';
const legacy = 'C:/Users/homepc/Documents/Курс системный аналитик/BASA_Course';
const selected = ['M06/INT-API-DESIGN', 'M07/DB-INTRO', 'M07/DB-RELATIONAL', 'M07/DB-STRUCTURE', 'M07/DB-PSQL'];
const read = p => fs.readFileSync(p, 'utf8');
const hash = p => crypto.createHash('sha256').update(fs.readFileSync(p)).digest('hex');
function files(dir) { return fs.readdirSync(dir, {withFileTypes:true}).flatMap(e => e.isDirectory() ? files(path.join(dir,e.name)) : [path.join(dir,e.name)]); }
const comparison = [];
for (const module of fs.readdirSync(path.join(legacy,'output'),{withFileTypes:true}).filter(e=>e.isDirectory())) {
  for (const topic of fs.readdirSync(path.join(legacy,'output',module.name),{withFileTypes:true}).filter(e=>e.isDirectory())) {
    const rel = `${module.name}/${topic.name}`;
    const oldDir=path.join(legacy,'output',rel), newDir=path.join(root,'output',rel);
    const oldFiles=files(oldDir);
    comparison.push({package:rel,oldFiles:oldFiles.length,newExists:fs.existsSync(newDir),
      same:oldFiles.filter(f=>{const n=path.join(newDir,path.relative(oldDir,f));return fs.existsSync(n)&&hash(f)===hash(n);}).length,
      newFiles:fs.existsSync(newDir)?files(newDir).length:0});
  }
}
const base = process.argv.includes('--destination') ? root : legacy;
const packages=[];
for (const rel of selected) {
  const dir=path.join(base,'output',rel), manifest=JSON.parse(read(path.join(dir,'lesson-manifest.json')));
  const markdown=files(dir).filter(f=>f.endsWith('.md'));
  const localLinks=[];
  for (const f of markdown) {
    for(const match of read(f).matchAll(/\[[^\]]*\]\(([^)]+)\)/g)) {
      const target=match[1].split(/\s+"/)[0];
      if(/^(https?:|mailto:|#)/.test(target))continue;
      const resolved=path.resolve(path.dirname(f),decodeURI(target.split('#')[0]));
      localLinks.push({file:path.relative(dir,f).replaceAll('\\','/'),target,exists:fs.existsSync(resolved)});
    }
  }
  const canonical=(manifest.projectChanges||[]).filter(f=>f.endsWith('.md')).map(f=>{
    const solution=path.join(dir,'project/solution',path.basename(f));
    const current=path.join(root,f);
    return {path:f,exists:fs.existsSync(current),sameAsSolution:fs.existsSync(solution)&&fs.existsSync(current)&&hash(solution)===hash(current)};
  });
  packages.push({package:rel,manifest,canonical,missingLocalLinks:localLinks.filter(x=>!x.exists),
    markdownFiles:markdown.length,mermaidBlocks:(read(path.join(dir,'lecture.md')).match(/^```mermaid/gm)||[]).length,
    files:files(dir).map(f=>({path:path.relative(dir,f).replaceAll('\\','/'),bytes:fs.statSync(f).size,sha256:hash(f)}))});
}
const result={date:'2026-12-02',source:legacy,destination:root,comparison,packages};
if(process.argv.includes('--save'))fs.writeFileSync(new URL(process.argv.includes('--destination')?'./verification.json':'./audit-before.json',import.meta.url),JSON.stringify(result,null,2)+'\n','utf8');
console.log(JSON.stringify({...result,packages:packages.map(p=>({...p,files:undefined}))},null,2));
