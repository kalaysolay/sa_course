import fs from 'node:fs/promises';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const viewerRoot = path.dirname(fileURLToPath(import.meta.url));
const projectRoot = path.resolve(viewerRoot, '..');
const vendorRoot = path.join(viewerRoot, 'public', 'vendor');

async function writeVendorFile(filename, content) {
  const destination = path.join(vendorRoot, filename);
  const current = await fs.readFile(destination, 'utf8').catch(error => {
    if (error.code !== 'ENOENT') throw error;
    return null;
  });
  // Git may check out the same JavaScript with CRLF on Windows.
  if (current?.replace(/\r\n/g, '\n') !== content.replace(/\r\n/g, '\n')) {
    await fs.writeFile(destination, content, 'utf8');
  }
}

await fs.mkdir(vendorRoot, { recursive: true });

await writeVendorFile(
  'mermaid.min.js',
  await fs.readFile(path.join(projectRoot, 'node_modules', 'mermaid', 'dist', 'mermaid.min.js'), 'utf8')
);

await writeVendorFile(
  'viz-global.js',
  await fs.readFile(path.join(projectRoot, 'node_modules', '@plantuml', 'core', 'viz-global.js'), 'utf8')
);

const plantUmlModule = await fs.readFile(
  path.join(projectRoot, 'node_modules', '@plantuml', 'core', 'plantuml.js'),
  'utf8'
);
const plantUmlBrowser = plantUmlModule.replace(
  /export\{C as render,D as renderToString\};\s*$/,
  'globalThis.PlantUMLCore={render:C,renderToString:D};'
);

if (plantUmlBrowser === plantUmlModule) {
  throw new Error('PlantUML browser export signature has changed.');
}

await writeVendorFile('plantuml.js', plantUmlBrowser);
console.log(`Viewer libraries prepared in ${vendorRoot}`);
