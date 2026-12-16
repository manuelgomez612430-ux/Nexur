// Pasa los textos fijos de los layouts/menús a res/values/strings_layouts.xml (español)
// y reemplaza cada atributo por @string/clave. Textos iguales comparten clave.
// Uso: node tools/i18n/extract-layouts.js <archivo-salida-lista.tsv>
// La lista (clave<TAB>texto) sirve para escribir la traducción en values-en.
const fs = require('fs');
const path = require('path');
const { decodeXml, androidEscape, slugKey } = require('./common');

const RES = path.join(__dirname, '..', '..', 'app', 'src', 'main', 'res');
const OUT_XML = path.join(RES, 'values', 'strings_layouts.xml');
const MAP_JSON = path.join(__dirname, 'layouts-map.json');
const listOut = process.argv[2];

const ATTR = /((?:android:(?:text|hint|contentDescription|title))|(?:app:(?:title|helperText|suffixText)))="([^"]*)"/g;
const HAS_WORD = /[A-Za-zÁÉÍÓÚÑáéíóúñü]{2,}/;

// Claves ya creadas (si se vuelve a correr, se reutilizan).
const existing = new Map(); // texto -> clave
const usedKeys = new Set();
if (fs.existsSync(MAP_JSON)) {
  const xml = fs.readFileSync(OUT_XML, 'utf8');
  for (const m of xml.matchAll(/<string name="([^"]+)"[^>]*>([\s\S]*?)<\/string>/g)) {
    usedKeys.add(m[1]);
  }
  const map = JSON.parse(fs.readFileSync(MAP_JSON, 'utf8'));
  for (const [k, v] of Object.entries(map)) existing.set(v, k);
}
// Evitar chocar con claves de otros archivos de values.
for (const f of fs.readdirSync(path.join(RES, 'values'))) {
  const xml = fs.readFileSync(path.join(RES, 'values', f), 'utf8');
  for (const m of xml.matchAll(/<string name="([^"]+)"/g)) usedKeys.add(m[1]);
}

const dirs = fs.readdirSync(RES).filter(d => /^(layout|menu)/.test(d));
let replaced = 0;
for (const d of dirs) {
  for (const f of fs.readdirSync(path.join(RES, d))) {
    if (!f.endsWith('.xml')) continue;
    const p = path.join(RES, d, f);
    const src = fs.readFileSync(p, 'utf8');
    const out = src.replace(ATTR, (all, attr, raw) => {
      if (raw.startsWith('@') || raw.startsWith('?')) return all;
      const text = decodeXml(raw);
      if (!HAS_WORD.test(text)) return all;
      let key = existing.get(text);
      if (!key) {
        const base = slugKey('l_', text);
        key = base;
        let i = 2;
        while (usedKeys.has(key)) key = `${base}_${i++}`;
        usedKeys.add(key);
        existing.set(text, key);
      }
      replaced++;
      return `${attr}="@string/${key}"`;
    });
    if (out !== src) fs.writeFileSync(p, out);
  }
}

const entries = [...existing.entries()].map(([text, key]) => ({ key, text }))
  .sort((a, b) => a.key.localeCompare(b.key));
let xml = '<?xml version="1.0" encoding="utf-8"?>\n<!-- Generado por tools/i18n/extract-layouts.js: textos de layouts y menús. -->\n<resources>\n';
for (const { key, text } of entries) {
  const fmt = text.includes('%') ? ' formatted="false"' : '';
  xml += `    <string name="${key}"${fmt}>${androidEscape(text)}</string>\n`;
}
xml += '</resources>\n';
fs.writeFileSync(OUT_XML, xml);
fs.writeFileSync(MAP_JSON, JSON.stringify(Object.fromEntries(entries.map(e => [e.key, e.text])), null, 1));
if (listOut) fs.writeFileSync(listOut, entries.map(e => `${e.key}\t${e.text.replace(/\n/g, '\\n')}`).join('\n') + '\n');
console.log(`atributos reemplazados: ${replaced}, textos únicos: ${entries.length}`);
