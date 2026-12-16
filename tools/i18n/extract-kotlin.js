// Pasa a strings_code.xml los textos fijos que el código Kotlin muestra en pantalla
// (Toast, diálogos, setText, .text =, notificaciones, ayudas propias como toast()).
// Cada literal se cambia por tr(R.string.clave[, args]) y las plantillas "$x" / "${expr}"
// pasan a %1$s, %2$s... con los mismos valores, así el español queda idéntico.
// No toca textos que el código compara (==, when, equals, contains...): podrían ser datos.
// Uso: node tools/i18n/extract-kotlin.js [--dry] [lista-salida.tsv]
const fs = require('fs');
const path = require('path');
const { androidEscape, slugKey } = require('./common');

const ROOT = path.join(__dirname, '..', '..');
const RES_VALUES = path.join(ROOT, 'app', 'src', 'main', 'res', 'values');
const OUT_XML = path.join(RES_VALUES, 'strings_code.xml');
const MAP_JSON = path.join(__dirname, 'code-map.json');
const args = process.argv.slice(2);
const DRY = args.includes('--dry');
const listOut = args.find(a => !a.startsWith('--'));
// --wide: segunda pasada más amplia (propiedades como title =, label =, ramas de if/when,
// textos de PDF/recibos, listas de opciones). Solo frases (con espacio o emoji), nunca
// textos sueltos de una palabra que podrían ser datos guardados.
const WIDE = args.includes('--wide');
const wideLog = [];

const SRC_DIRS = ['app/src/main/java', 'feature_hotel/src/main', 'feature_loans/src/main', 'feature_products/src/main'];
const HAS_WORD = /[A-Za-zÁÉÍÓÚÑáéíóúñü]{2,}/;

function walk(dir, out = []) {
  if (!fs.existsSync(dir)) return out;
  for (const e of fs.readdirSync(dir, { withFileTypes: true })) {
    const p = path.join(dir, e.name);
    if (e.isDirectory()) walk(p, out);
    else if (e.name.endsWith('.kt')) out.push(p);
  }
  return out;
}

/** Lee un literal "..." desde src[i] === '"'. Devuelve {end, parts} o null (raw string u otro). */
function parseLiteral(src, i) {
  if (src[i] !== '"' || src.startsWith('"""', i)) return null;
  let j = i + 1;
  const parts = []; // {t:'s', v} | {t:'e', v}
  let buf = '';
  while (j < src.length) {
    const c = src[j];
    if (c === '\n') return null;
    if (c === '"') { if (buf) parts.push({ t: 's', v: buf }); return { end: j + 1, parts }; }
    if (c === '\\') {
      const n = src[j + 1];
      const map = { n: '\n', t: '\t', r: '\r', b: '\b', '"': '"', "'": "'", '\\': '\\', $: '$' };
      if (n === 'u') { buf += String.fromCharCode(parseInt(src.substr(j + 2, 4), 16)); j += 6; continue; }
      if (!(n in map)) return null;
      buf += map[n]; j += 2; continue;
    }
    if (c === '$') {
      if (src[j + 1] === '{') {
        let depth = 1, k = j + 2;
        while (k < src.length && depth > 0) {
          const ch = src[k];
          if (ch === '"') { const inner = skipString(src, k); if (inner < 0) return null; k = inner; continue; }
          if (ch === '\'') { const q = src.indexOf('\'', k + (src[k + 1] === '\\' ? 3 : 2)); if (q < 0) return null; k = q + 1; continue; }
          if (ch === '\n') return null;
          if (ch === '{') depth++;
          if (ch === '}') depth--;
          k++;
        }
        if (depth) return null;
        if (buf) { parts.push({ t: 's', v: buf }); buf = ''; }
        parts.push({ t: 'e', v: src.slice(j + 2, k - 1).trim() });
        j = k; continue;
      }
      const m = /^[A-Za-z_][A-Za-z0-9_]*/.exec(src.slice(j + 1, j + 80));
      if (m) {
        if (buf) { parts.push({ t: 's', v: buf }); buf = ''; }
        parts.push({ t: 'e', v: m[0] });
        j += 1 + m[0].length; continue;
      }
    }
    buf += c; j++;
  }
  return null;
}

/** Salta un literal anidado dentro de ${...}; devuelve el índice tras la comilla de cierre. */
function skipString(src, k) {
  const lit = parseLiteral(src, k);
  return lit ? lit.end : -1;
}

const SINKS = [
  /Toast\.makeText\(\s*[\w.@]+(?:\(\))?\s*,\s*$/,
  /(?:Snackbar\.make|Intent\.createChooser)\(\s*[\w.@]+(?:\(\))?\s*,\s*$/,
  /\.(?:setTitle|setMessage|setPositiveButton|setNegativeButton|setNeutralButton|setText|setHint|setError|setContentTitle|setContentText|setSubtitle|setTicker|setSubText|setBigContentTitle|setSummaryText)\(\s*$/,
  /(?:^|[^\w.])(?:toast|showToast|showError|showMessage|showInfo|showSnackbar|requireLoginForGuest)\(\s*$/,
  /\.(?:text|hint|error|title|subtitle|contentDescription)\s*=\s*$/,
  /^[ \t]*(?:text|hint)\s*=\s*$/m,
];

// Respuestas locales de Nexi (sin IA): failure("...") y message = "..." en los archivos Nexi*.kt.
// Solo cuando el literal es todo el valor (seguido de , ) o fin de línea), para no dejar frases a medias.
const NEXI_SINKS = [
  /(?:^|[^\w.])failure\(\s*$/,
  /^[ \t]*message\s*=\s*$/m,
];

function isSink(before, nexiFile) {
  const tail = before.slice(-160);
  const lineStart = tail.lastIndexOf('\n');
  const line = tail.slice(lineStart + 1);
  const sinks = nexiFile ? SINKS.concat(NEXI_SINKS) : SINKS;
  return sinks.some(re => re.test(re.flags.includes('m') ? line : tail));
}

const WIDE_SKIP_FILES = /^(\w*Dao|\w*Migrat\w*|\w*Database\w*|\w*Schema\w*|GeminiHelper|NexiToolbox|ExpenseSmartParser|SpanishInputHelper|NexiIntent\w*|\w*Parser|\w*Prompt\w*)\.kt$/;
const WIDE_PROP = /(?:^|[\s(,])(?:title|subtitle|message|hint|label|description|helper|helperText|caption|text|contentDescription|statusBannerText|syncStatusText|detailLabel|nexiMessage|userMessage|detailedMessage|placeholder|emptyText|buttonText|actionLabel|subtitleText|titleText|body|summary|headline|reason|tip|note|errorMessage|successMessage|confirmText|cta|ctaText|badge|chipText|footer|header|prompt)\s*=\s*$/;
const WIDE_CALL = /(?:\.drawText|\bappend|\bappendLine|\.add|\btext|\.text|\btitleRow|\bcreateStyledEditText|\bcreateFieldLabel|\bshowStatus|\bnexiSay|\bappendOrSetTemplate|\.Error|\.empty|\bTile|\bLoadingStep|\bProductDeliveryTagUi|\brequireLoginForGuest|\bsetContentDescription|\bsetTooltipText|Exception|\bshowDialog|\bshowConfirm\w*|\bconfirm|\bsnack\w*|\bnotify\w*|\bshow\w*)\(\s*$/;
// Ramas y valores: else, ->, ?:, +, +=, ( , ifBlank { "…" }, if (…) "…", return "…".
const WIDE_FLOW = /(?:\belse|->|\?:|\+=?|,|\(|\{|\)|\breturn|\bthen)\s*$/;
const WIDE_DENY = /(?:execSQL|rawQuery|@Query|DateFormat\(|ofPattern\(|DateTimeFormatter|NumberFormat|ErrorReporter|\.report\(|recordException|Crashlytics|\.log\(|Timber|setCustomKey|logEvent|Regex\(|\.contains\(|\bput\w*\(|collection\(|document\(|where\w*\(|getString\(|\.get\(|\bto\s*$|Log\.|println|const val|@\w+\(|\bkey\s*=|Key\s*=|\.update\(|\.set\(|mapOf\(|hashMapOf\(|\bfield|SharedPreferences|\.equals|startsWith|endsWith|matches|split\(|replace\(|Intent\(|setAction|action\s*=|\bid\s*=|\bname\s*=|type\s*=|status\s*=|category\s*=|categoria|metodo|method\s*=|unit\s*=|role\s*=|tag\s*=)/;
// Debe parecer español: tilde, ñ, ¿¡ o una palabra común en minúscula. Evita SQL, claves y nombres técnicos.
const SPANISH = /[áéíóúñÁÉÍÓÚÑ¿¡]|(?:^|[^\w])(?:de|la|el|los|las|para|con|tu|tus|su|sus|una|un|no|por|que|del|en|y|o|se|es|al|mi|sin|hay|ya|aquí|este|esta|tienes|puedes|hoy|cada|todo|todos|nuevo|nueva)(?=[^\w]|$)/;
const SQL = /\b(?:AND|OR|NOT|NULL|IS|IN|DROP|TABLE|CREATE|ALTER|INDEX|EXISTS|LIMIT|JOIN|SET|VALUES|INTO|SELECT|UPDATE|DELETE|INSERT|FROM|WHERE)\b/;
function sentenceLike(plain) {
  if (!SPANISH.test(plain) || SQL.test(plain)) return false;
  return /[A-Za-zÁÉÍÓÚÑáéíóúñ]{2,}\s+[A-Za-zÁÉÍÓÚÑáéíóúñ¿¡]/.test(plain) || /^[^\x00-\x7F]/.test(plain.trim()) && /[A-Za-z]{3,}/.test(plain);
}
function wideSink(before, lineBefore, plain) {
  if (/const val[^\n]*=\s*\n?[ \t]*$/.test(before.slice(-120))) return false;
  if (/\b(?:SELECT|UPDATE|DELETE|INSERT|FROM|WHERE|ORDER BY)\b/.test(plain) || /https?:|\{\"|^[\w.\/-]+$/.test(plain)) return false;
  const tail = before.slice(-160);
  // Solo cuenta lo escrito después del último ; (id = ...; text = "...").
  if (WIDE_DENY.test(lineBefore.slice(lineBefore.lastIndexOf(';') + 1))) return false;
  if (SQL.test(plain)) return false;
  if (WIDE_PROP.test(lineBefore) || WIDE_PROP.test(tail)) return /[A-Za-zÁÉÍÓÚáéíóúñ]{2,}/.test(plain) && (SPANISH.test(plain) || /^[A-ZÁÉÍÓÚ][a-záéíóúñ]+$/.test(plain.trim()));
  if (WIDE_CALL.test(tail)) return sentenceLike(plain);
  // En listas y ramas, los textos en minúscula suelen ser palabras clave que el código busca
  // ("buenas tardes", "ciento ocho", frases prohibidas): se dejan.
  const startsLower = /^[a-záéíóúñü]/.test(plain);
  if (WIDE_FLOW.test(tail)) return !startsLower && sentenceLike(plain);
  if (/^[ \t]*$/.test(lineBefore)) return !startsLower && sentenceLike(plain);
  return false;
}

// Textos que el código compara: no se traducen.
function collectCompared(files) {
  const set = new Set();
  const re = /(?:==|!=|equals\(|contains\(|startsWith\(|endsWith\(|indexOf\(|split\(|replace\(|removePrefix\(|removeSuffix\(|substringAfter\(|substringBefore\(|in setOf\(|in listOf\()\s*"((?:[^"\\\n]|\\.)*)"|"((?:[^"\\\n]|\\.)*)"\s*(?:->|==|!=|,\s*ignoreCase)/g;
  for (const f of files) {
    const src = fs.readFileSync(f, 'utf8');
    for (const m of src.matchAll(re)) set.add(m[1] ?? m[2]);
  }
  return set;
}

const files = SRC_DIRS.flatMap(d => walk(path.join(ROOT, d)));
const compared = collectCompared(files);

const textToKey = new Map();
const usedKeys = new Set();
if (fs.existsSync(MAP_JSON)) {
  for (const [k, v] of Object.entries(JSON.parse(fs.readFileSync(MAP_JSON, 'utf8')))) { textToKey.set(v, k); usedKeys.add(k); }
}
for (const f of fs.readdirSync(RES_VALUES)) {
  if (f === 'strings_code.xml') continue;
  for (const m of fs.readFileSync(path.join(RES_VALUES, f), 'utf8').matchAll(/<string name="([^"]+)"/g)) usedKeys.add(m[1]);
}

let total = 0, filesChanged = 0;
for (const f of files) {
  if (f.endsWith(path.join('util', 'Tr.kt'))) continue;
  const src = fs.readFileSync(f, 'utf8');
  const pkg = (/^package\s+([\w.]+)/m.exec(src) || [])[1] || '';
  const hasAppR = pkg === 'com.gomezmart.app' || /^import com\.gomezmart\.app\.R$/m.test(src);
  const rRef = hasAppR ? 'R' : 'com.gomezmart.app.R';
  const nexiFile = /^Nexi\w*\.kt$/.test(path.basename(f));
  let out = '';
  let last = 0;
  let count = 0;
  let i = src.indexOf('"');
  while (i >= 0) {
    const lit = parseLiteral(src, i);
    if (!lit) { i = src.indexOf('"', i + (src.startsWith('"""', i) ? 3 : 1)); continue; }
    const before = src.slice(Math.max(0, i - 200), i);
    // Ignorar comentarios de línea.
    const lineBefore = before.slice(before.lastIndexOf('\n') + 1);
    const plain = lit.parts.filter(p => p.t === 's').map(p => p.v).join('');
    const rawText = src.slice(i + 1, lit.end - 1);
    let ok = !lineBefore.includes('//') && isSink(before, nexiFile) && HAS_WORD.test(plain) && !compared.has(rawText);
    if (!ok && WIDE && !WIDE_SKIP_FILES.test(path.basename(f)) && !lineBefore.includes('//') && !/^\s*\*/.test(lineBefore)
        && HAS_WORD.test(plain) && !compared.has(rawText) && wideSink(before, lineBefore, plain)) {
      ok = true;
      wideLog.push(path.relative(ROOT, f) + ':' + (src.slice(0, i).split('\n').length) + '\t' + lineBefore.trim().slice(-40) + ' «' + rawText.slice(0, 70) + '»');
    }
    // Assign "text =" como argumento con nombre: dejarlo (podría ser un dato).
    if (ok && /^[ \t]*(?:text|hint)\s*=\s*$/.test(lineBefore)) {
      const rest = src.slice(lit.end, src.indexOf('\n', lit.end));
      if (/^\s*,/.test(rest)) ok = false;
    }
    if (ok && nexiFile && !SINKS.some(re => re.test(re.flags.includes('m') ? lineBefore : before.slice(-160)))) {
      const rest = src.slice(lit.end, src.indexOf('\n', lit.end));
      if (!/^\s*(?:[,)]|$)/.test(rest)) ok = false;
    }
    if (ok) {
      const exprs = lit.parts.filter(p => p.t === 'e').map(p => p.v);
      let n = 0;
      const text = lit.parts.map(p => p.t === 'e' ? `%${++n}$s` : (exprs.length ? p.v.replace(/%/g, '%%') : p.v)).join('');
      let key = textToKey.get(text);
      if (!key) {
        const base = slugKey('c_', text.replace(/%\d\$s/g, ' '));
        key = base; let k = 2;
        while (usedKeys.has(key)) key = `${base}_${k++}`;
        usedKeys.add(key); textToKey.set(text, key);
      }
      const call = `tr(${rRef}.string.${key}${exprs.map(e => `, ${e}`).join('')})`;
      out += src.slice(last, i) + call;
      last = lit.end;
      count++;
    }
    i = src.indexOf('"', lit.end);
  }
  if (!count) continue;
  out += src.slice(last);
  if (pkg !== 'com.gomezmart.app.util' && !/^import com\.gomezmart\.app\.util\.tr$/m.test(out)) {
    const imports = [...out.matchAll(/^import .+$/gm)];
    const at = imports.length ? imports[imports.length - 1].index + imports[imports.length - 1][0].length
      : out.indexOf('\n', out.search(/^package /m));
    out = out.slice(0, at) + '\nimport com.gomezmart.app.util.tr' + out.slice(at);
  }
  total += count; filesChanged++;
  if (!DRY) fs.writeFileSync(f, out);
}

const entries = [...textToKey.entries()].map(([text, key]) => ({ key, text })).sort((a, b) => a.key.localeCompare(b.key));
if (!DRY) {
  let xml = '<?xml version="1.0" encoding="utf-8"?>\n<!-- Generado por tools/i18n/extract-kotlin.js: textos que el código muestra. -->\n<resources>\n';
  for (const { key, text } of entries) {
    const hasArgs = /%\d\$s/.test(text);
    const fmt = !hasArgs && text.includes('%') ? ' formatted="false"' : '';
    xml += `    <string name="${key}"${fmt}>${androidEscape(text)}</string>\n`;
  }
  xml += '</resources>\n';
  fs.writeFileSync(OUT_XML, xml);
  fs.writeFileSync(MAP_JSON, JSON.stringify(Object.fromEntries(entries.map(e => [e.key, e.text])), null, 1));
}
if (WIDE && process.env.WIDE_LOG) fs.writeFileSync(process.env.WIDE_LOG, wideLog.join('\n') + '\n');
if (listOut) fs.writeFileSync(listOut, entries.map(e => `${e.key}\t${e.text.replace(/\n/g, '\\n')}`).join('\n') + '\n');
console.log(`literales: ${total} en ${filesChanged} archivos, textos únicos: ${entries.length}, excluidos por comparación: ${compared.size}`);
