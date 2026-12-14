import fs from 'node:fs';
import path from 'node:path';

const ROOT = path.resolve(import.meta.dirname, '..');
const SOURCE_EXTS = new Set(['.js', '.mjs', '.cjs', '.ts']);

function walk(dir, out = []) {
  if (!fs.existsSync(dir)) return out;
  for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
    if (entry.name === 'node_modules' || entry.name === 'dist' || entry.name.startsWith('.')) continue;
    const full = path.join(dir, entry.name);
    if (entry.isDirectory()) walk(full, out);
    else if (SOURCE_EXTS.has(path.extname(entry.name))) out.push(full);
  }
  return out;
}

/**
 * Strips comments and optionally string/template contents while preserving newlines,
 * so reported line numbers remain exact without parsing full ASTs.
 */
function stripComments(src, { keepStrings = true } = {}) {
  let out = '';
  let i = 0;
  let mode = 'code'; // code | line | block | single | double | template
  while (i < src.length) {
    const ch = src[i];
    const next = src[i + 1];
    if (mode === 'line') {
      if (ch === '\n') { mode = 'code'; out += '\n'; }
      i += 1;
      continue;
    }
    if (mode === 'block') {
      if (ch === '*' && next === '/') { mode = 'code'; i += 2; out += ' '; continue; }
      if (ch === '\n') out += '\n';
      i += 1;
      continue;
    }
    if (mode === 'single' || mode === 'double' || mode === 'template') {
      const q = mode === 'single' ? "'" : mode === 'double' ? '"' : '`';
      if (ch === '\\' && i + 1 < src.length) {
        if (keepStrings) out += src.slice(i, i + 2);
        else if (next === '\n') out += '\n';
        i += 2;
        continue;
      }
      if (ch === q) {
        mode = 'code';
        if (keepStrings) out += ch;
        i += 1;
        continue;
      }
      if (keepStrings) out += ch;
      else if (ch === '\n') out += '\n';
      i += 1;
      continue;
    }
    if (ch === '/' && next === '/') { mode = 'line'; i += 2; continue; }
    if (ch === '/' && next === '*') { mode = 'block'; i += 2; continue; }
    if (ch === "'") { mode = 'single'; if (keepStrings) out += ch; i += 1; continue; }
    if (ch === '"') { mode = 'double'; if (keepStrings) out += ch; i += 1; continue; }
    if (ch === '`') { mode = 'template'; if (keepStrings) out += ch; i += 1; continue; }
    out += ch;
    i += 1;
  }
  return out;
}

const PURE_CODE_RULES = [
  { re: /(?:^|[^.\w])window\s*[.[)]|typeof\s+window\b/, msg: 'browser global `window` is forbidden in pure domain modules' },
  { re: /(?:^|[^.\w])document\s*[.[)]|typeof\s+document\b/, msg: 'browser global `document` is forbidden in pure domain modules' },
  { re: /(?:^|[^.\w])(?:localStorage|sessionStorage)\b/, msg: 'Web Storage API is forbidden in pure domain modules' },
  { re: /(?:^|[^.\w])navigator\s*[.[)]|typeof\s+navigator\b/, msg: 'browser global `navigator` is forbidden in pure domain modules' },
  { re: /\bglobalThis\s*\.\s*(?:window|document|localStorage|sessionStorage|navigator|process|Buffer)\b/, msg: 'platform `globalThis` property is forbidden in pure domain modules' },
  { re: /(?:^|[^.\w])process\s*[.[)]|typeof\s+process\b/, msg: 'Node global `process` is forbidden in pure domain modules' },
];

const PURE_IMPORT_RULES = [
  { re: /(?:from\s+|import\s+|require\s*\(\s*)['"](?:node:|fs|path|os|child_process|electron|@capacitor\/)/, msg: 'platform/Node/Capacitor import is forbidden in pure domain modules' },
];

const SINK_RULES = [
  { re: /\beval\s*\(/, msg: 'unsafe sink `eval()` is forbidden' },
  { re: /\bnew\s+Function\s*\(/, msg: 'unsafe sink `new Function()` is forbidden' },
  { re: /\bdocument\.write\s*\(/, msg: 'unsafe sink `document.write()` is forbidden' },
  { re: /\bdangerouslySetInnerHTML\b/, msg: 'unsafe sink `dangerouslySetInnerHTML` is forbidden' },
  { re: /\bnodeIntegration\s*:\s*true\b/, msg: 'Electron `nodeIntegration: true` is forbidden' },
  { re: /\bcontextIsolation\s*:\s*false\b/, msg: 'Electron `contextIsolation: false` is forbidden' },
  { re: /\bwebSecurity\s*:\s*false\b/, msg: 'Electron `webSecurity: false` is forbidden' },
];

const violations = [];

function checkPatternList(rel, lines, rules) {
  for (let idx = 0; idx < lines.length; idx++) {
    const line = lines[idx];
    for (const { re, msg } of rules) {
      if (re.test(line)) violations.push(`${rel}:${idx + 1}: ${msg}`);
    }
  }
}

for (const sub of ['src/daft-protocol', 'src/fit']) {
  for (const file of walk(path.join(ROOT, sub))) {
    const rel = path.relative(ROOT, file).replace(/\\/g, '/');
    const raw = fs.readFileSync(file, 'utf8');
    checkPatternList(rel, stripComments(raw, { keepStrings: true }).split('\n'), PURE_IMPORT_RULES);
    checkPatternList(rel, stripComments(raw, { keepStrings: false }).split('\n'), PURE_CODE_RULES);
    if (sub === 'src/daft-protocol' && /@ts-(?:ignore|nocheck)\b/.test(raw)) {
      violations.push(`${rel}: \`@ts-ignore\` / \`@ts-nocheck\` is forbidden in strict protocol code`);
    }
  }
}

for (const sub of ['src', 'electron', 'server']) {
  for (const file of walk(path.join(ROOT, sub))) {
    const rel = path.relative(ROOT, file).replace(/\\/g, '/');
    const raw = fs.readFileSync(file, 'utf8');
    const commentsStripped = stripComments(raw, { keepStrings: true }).split('\n');
    const codeOnly = stripComments(raw, { keepStrings: false }).split('\n');
    checkPatternList(rel, codeOnly, SINK_RULES);
    if (sub === 'src' && !rel.startsWith('src/platform/')) {
      checkPatternList(rel, commentsStripped, [
        { re: /(?:from\s+|import\s+|require\s*\(\s*)['"]@capacitor\//, msg: 'Capacitor imports are restricted to src/platform/' },
      ]);
    }
  }
}

if (violations.length) {
  console.error('Boundary/security lint failed:\n' + violations.map((v) => `  - ${v}`).join('\n'));
  process.exit(1);
}
console.log('Boundary & sink lint passed.');
