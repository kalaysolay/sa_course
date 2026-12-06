import fs from 'node:fs/promises';
import {FileBlob,SpreadsheetFile} from '@oai/artifact-tool';
const input=await FileBlob.load('D:/Projects/sa_course/output/План лекций курса системного аналитика.updated.xlsx');
const workbook=await SpreadsheetFile.importXlsx(input);
const inspection=await workbook.inspect({kind:'table',range:"'План лекций'!D42:J44",include:'values',tableMaxRows:3,tableMaxCols:7});
console.log(inspection.ndjson);
for(const row of [42,44]){
 const preview=await workbook.render({sheetName:'План лекций',range:`D${row}:F${row}`,scale:1});
 await fs.writeFile(new URL(`./tracker-row-${row}.png`,import.meta.url),new Uint8Array(await preview.arrayBuffer()));
}
