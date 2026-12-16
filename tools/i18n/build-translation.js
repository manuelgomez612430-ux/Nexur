// Arma values-<idioma>/<archivo>.xml a partir de la lista española (clave<TAB>texto) y de
// archivos de traducción "N<TAB>texto" (N = número de línea de la lista, desde 1).
// Uso: node tools/i18n/build-translation.js <lista-es.tsv> <salida.xml> <trad1.tsv> [trad2.tsv ...]
const fs = require('fs');
const { androidEscape } = require('./common');

const [listPath, outPath, ...transPaths] = process.argv.slice(2);
const keys = fs.readFileSync(listPath, 'utf8').split('\n').filter(Boolean).map(l => l.split('\t')[0]);
const trans = new Map();
for (const p of transPaths) {
  for (const line of fs.readFileSync(p, 'utf8').split('\n')) {
    if (!line.trim()) continue;
    const tab = line.indexOf('\t');
    const n = parseInt(line.slice(0, tab), 10);
    if (!Number.isInteger(n) || n < 1 || n > keys.length) throw new Error(`línea inválida en ${p}: ${line}`);
    if (trans.has(n)) throw new Error(`número repetido ${n} en ${p}`);
    trans.set(n, line.slice(tab + 1).replace(/\\n/g, '\n'));
  }
}
const missing = keys.map((_, i) => i + 1).filter(n => !trans.has(n));
let xml = '<?xml version="1.0" encoding="utf-8"?>\n<!-- Generado por tools/i18n/build-translation.js -->\n<resources>\n';
keys.forEach((key, i) => {
  const t = trans.get(i + 1);
  if (t === undefined) return;
  const fmt = t.includes('%') ? ' formatted="false"' : '';
  xml += `    <string name="${key}"${fmt}>${androidEscape(t)}</string>\n`;
});
xml += '</resources>\n';
fs.writeFileSync(outPath, xml);
console.log(`traducidos: ${trans.size}/${keys.length}${missing.length ? `, faltan: ${missing.slice(0, 20).join(',')}` : ''}`);
