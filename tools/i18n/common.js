// Utilidades compartidas de los scripts de traducción.

function decodeXml(s) {
  return s
    .replace(/&#x([0-9a-fA-F]+);/g, (_, h) => String.fromCodePoint(parseInt(h, 16)))
    .replace(/&#(\d+);/g, (_, d) => String.fromCodePoint(parseInt(d, 10)))
    .replace(/&quot;/g, '"').replace(/&apos;/g, "'")
    .replace(/&lt;/g, '<').replace(/&gt;/g, '>').replace(/&amp;/g, '&');
}

/** Texto plano -> contenido de <string> de Android. */
function androidEscape(text) {
  let s = text
    .replace(/\\/g, '\\\\')
    .replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;')
    .replace(/'/g, "\\'").replace(/"/g, '\\"')
    .replace(/\n/g, '\\n').replace(/\t/g, '\\t');
  if (s.startsWith('@') || s.startsWith('?')) s = '\\' + s;
  // Espacios al inicio/fin se perderían: proteger con comillas.
  if (/^\s|\s$/.test(text) || / {2}/.test(text)) s = `"${s.replace(/\\"/g, '\\"')}"`;
  return s;
}

function slugKey(prefix, text) {
  const ascii = text.normalize('NFD').replace(/[\u0300-\u036f]/g, '').toLowerCase()
    .replace(/[^a-z0-9]+/g, '_').replace(/^_+|_+$/g, '');
  const words = ascii.split('_').filter(Boolean).slice(0, 6).join('_').slice(0, 40).replace(/_+$/, '');
  return prefix + (words || 'txt');
}

module.exports = { decodeXml, androidEscape, slugKey };
