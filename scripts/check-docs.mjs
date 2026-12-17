// Checks the Markdown docs against the repository, so they can't drift unnoticed.
//
//   node scripts/check-docs.mjs           links, anchors, paths, npm scripts, page headers
//   node scripts/check-docs.mjs --stale   pages whose sources changed after their check (advice)
//   ... --root <dir>                      another repository (for the tests)
//
// Only files git tracks are read: `git add` a new page first.
//
// A file in backticks counts as a path when it starts with a folder of the repository,
// or is the name of a code or Markdown file (`riders.js`, `ble/uuids.js`), which then has
// to be the end of a tracked path. Commands and other text in backticks are left alone.
import {execFileSync, spawnSync} from 'node:child_process';
import {existsSync, readFileSync} from 'node:fs';
import path from 'node:path';
import {fileURLToPath} from 'node:url';

const args = process.argv.slice(2);
const rootArg = args.indexOf('--root');
const ROOT = rootArg >= 0
    ? path.resolve(args[rootArg + 1])
    : path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');

// Old docs, replaced batch by batch (DOCS_PLAN.md). Only their links and pictures are
// checked. A PR that removes one takes it off this list; the last one leaves it empty.
const LEGACY = [
    'docs/daft-fit/',
    'docs/developer-guide.md',
    'docs/mcp-coach.md',
    'docs/superpowers/',
    'docs/user-guide.md',
    'docs/walkthrough/',
    'DOCS_AUDIT.md',
    'DOCS_PLAN.md',
];
const ARCHIVE = 'docs/archive/';
const INDEX = 'docs/README.md';
// instructions for coding agents, not docs
const SKIP = ['AGENTS.md', 'CLAUDE.md'];
const AUDIENCES = ['user', 'contributor', 'maintainer'];
const CODE_FILE = /\.(?:js|mjs|cjs|ts|java|css|md)$/;
const PICTURE = /\.(?:png|jpe?g|gif|svg|webp|mp4|webm)$/i;

const git = (...a) => execFileSync('git', a, {cwd: ROOT, encoding: 'utf8', maxBuffer: 64 * 1024 * 1024});
const under = (file, list) => list.some(p => p.endsWith('/') ? file.startsWith(p) : file === p);

const files = git('ls-files', '-z').split('\0').filter(f => f && existsSync(path.join(ROOT, f)));
const known = new Set(files);
for(const f of files) {
    for(let d = path.posix.dirname(f); d !== '.'; d = path.posix.dirname(d)) known.add(d);
}
const topDirs = new Set(files.filter(f => f.includes('/')).map(f => f.split('/')[0]));
const scripts = JSON.parse(readFileSync(path.join(ROOT, 'package.json'), 'utf8')).scripts ?? {};
const read = f => readFileSync(path.join(ROOT, f), 'utf8').replace(/^\uFEFF/, '').replace(/\r\n/g, '\n');
const pages = files.filter(f => f.endsWith('.md') && !SKIP.includes(f));

const errors = [];
const warnings = [];
const report = (list, file, line, text) => list.push(`${file}:${line}  ${text}`);

// `a/{b,c}.js` is two paths
function expand(p) {
    const m = /\{([^{}]*)\}/.exec(p);
    if(!m) return [p];
    return m[1].split(',').flatMap(x => expand(p.slice(0, m.index) + x.trim() + p.slice(m.index + m[0].length)));
}

// Made by a build or a test run, such as `dist/`: not tracked, but not a mistake.
// With and without the last slash, or the answer depends on the folder being there.
function isIgnored(p) {
    return [p, `${p}/`].some(x => spawnSync('git', ['check-ignore', '-q', '--', x], {cwd: ROOT}).status === 0);
}

function exists(p) {
    const clean = p.replace(/\/+$/, '');
    if(!clean.includes('*')) return known.has(clean) || isIgnored(clean);
    const re = new RegExp(`^${clean
        .replace(/[.+?^${}()|[\]\\]/g, '\\$&')
        .replace(/\*\*\/|\*\*|\*/g, s => ({'**/': '(?:.*/)?', '**': '.*', '*': '[^/]*'})[s])}$`);
    return [...known].some(f => re.test(f));
}

const blank = s => s.replace(/[^\n]/g, ' ');
// A code span ends with as many backticks as it starts with. It can run over a line end,
// but not into another paragraph, table row, list item, heading or quote.
const SPAN = /(?<![`\\])(`+)(?!`)((?:(?!\n\s*(?:\n|[|#>]|[-*+]\s|\d+[.)]\s))[\s\S])*?[^`])\1(?!`)/g;

// A page in parts, each as long as the page so that positions stay right:
// prose (no fenced blocks or comments), plain (no code spans either), fenced (only those blocks).
const partsCache = new Map();
function parts(file) {
    if(partsCache.has(file)) return partsCache.get(file);
    const prose = [];
    const fenced = [];
    let fence = null;
    let openAt = 0;
    read(file).split('\n').forEach((line, i) => {
        if(fence) {
            const end = /^[\s>]*(`{3,}|~{3,})\s*$/.exec(line);
            const closes = end && end[1][0] === fence[0] && end[1].length >= fence.length;
            if(closes) fence = null;
            prose.push('');
            fenced.push(closes ? '' : line);
            return;
        }
        const start = /^\s*(?:(?:>|[-*+]\s|\d+[.)]\s)\s*)*(`{3,}|~{3,})(.*)$/.exec(line);
        if(start && !(start[1][0] === '`' && start[2].includes('`'))) {
            fence = start[1];
            openAt = i + 1;
            prose.push('');
        } else {
            prose.push(line);
        }
        fenced.push('');
    });
    const text = prose.join('\n').replace(/<!--[\s\S]*?-->/g, blank);
    const result = {
        prose: text,
        plain: text.replace(SPAN, blank),
        spans: [...text.matchAll(SPAN)].map(m => ({line: lineAt(text, m.index), text: m[2].replace(/\s+/g, ' ').trim()})),
        fenced: fenced.map((t, i) => ({line: i + 1, text: t})).filter(x => x.text),
        unclosed: fence ? openAt : 0,
    };
    partsCache.set(file, result);
    return result;
}

const lineAt = (text, i) => text.slice(0, i).split('\n').length;

// The names GitHub gives to headings, and ids set by hand.
const anchorCache = new Map();
function anchors(file) {
    if(anchorCache.has(file)) return anchorCache.get(file);
    const found = new Set();
    const seen = new Map();
    const {prose, plain} = parts(file);
    const add = title => {
        const slug = title
            // what is in code stays as it is: `<table>` is no tag there, and `_` no emphasis
            .replace(SPAN, (_, ticks, code) => code.replace(/[<>]/g, '').replace(/_/g, '\u0001'))
            .replace(/!?\[([^\]]*)\](?:\([^)]*\)|\[[^\]]*\])/g, '$1')
            .replace(/<[^>]+>/g, '')
            .replace(/(?<![\p{L}\p{N}_])(_{1,3})(?=\S)(.+?)(?<=\S)\1(?![\p{L}\p{N}_])/gu, '$2')
            .replace(/\u0001/g, '_')
            .trim().toLowerCase()
            .replace(/[^\p{L}\p{N}\p{M}_\- ]/gu, '')
            .replace(/ /g, '-');
        const n = seen.get(slug) ?? 0;
        seen.set(slug, n + 1);
        found.add(n ? `${slug}-${n}` : slug);
    };
    const lines = prose.split('\n');
    lines.forEach((line, i) => {
        const m = /^\s*(?:(?:>|[-*+]\s|\d+[.)]\s)\s*)*#{1,6}\s+(.+?)(?:\s+#+)?\s*$/.exec(line);
        if(m) add(m[1]);
        else if(/^ {0,3}(?:=+|-{2,})\s*$/.test(line) && /^ {0,3}[^\s|>#-]/.test(lines[i - 1] ?? '')) add(lines[i - 1]);
    });
    for(const m of plain.matchAll(/<[a-z][^>]*\s(?:id|name)=["']([^"']+)["']/gi)) found.add(m[1]);
    anchorCache.set(file, found);
    return found;
}

// Every link and picture in a page: [{line, target}]
function links(text) {
    const out = [];
    const add = (i, target) => out.push({line: lineAt(text, i), target: target.replace(/^<|>$/g, '')});
    // one level of brackets inside the address, as in `a_(b).md`
    for(const m of text.matchAll(/(?<!\\)\]\(\s*(<[^>\n]*>|(?:[^\s()]|\([^\s()]*\))+)(?:\s+(?:"[^"]*"|'[^']*'|\([^)]*\)))?\s*\)/g)) add(m.index, m[1]);
    for(const m of text.matchAll(/^ {0,3}\[(?!\^)[^\]\n]+\]:\s*(\S+)/gm)) add(m.index, m[1]);
    for(const tag of text.matchAll(/<[a-z][^>]*>/gi)) {
        for(const m of tag[0].matchAll(/\s(href|src|srcset|poster)=(?:"([^"]*)"|'([^']*)'|([^\s"'>]+))/gi)) {
            const value = (m[2] ?? m[3] ?? m[4]).trim();
            // `a.png 1x, b.png 2x`
            const targets = m[1].toLowerCase() === 'srcset' ? value.split(',').map(x => x.trim().split(/\s+/)[0]) : [value];
            for(const t of targets) if(t) add(tag.index, t);
        }
    }
    return out;
}

// <!-- audience: contributor | sources: src/db.js, src/storage/ | checked: 2026-12-20 -->
function header(text) {
    const m = /^<!--\s*(.*?)\s*-->/.exec(text);
    if(!m) return null;
    const fields = {};
    for(const part of m[1].split('|')) {
        const i = part.indexOf(':');
        if(i > 0) fields[part.slice(0, i).trim()] = part.slice(i + 1).trim();
    }
    if(!('audience' in fields || 'sources' in fields || 'checked' in fields)) return null;
    // a comma inside {a,b} doesn't split
    const list = s => (s ?? '').split(/,(?![^{]*\})/).map(x => x.trim()).filter(Boolean);
    return {audience: list(fields.audience), sources: list(fields.sources), checked: fields.checked ?? ''};
}

// Paths in a code span: `./src/{a, b}.js:12` gives src/a.js and src/b.js.
function pathsIn(span) {
    const t = span
        .replace(/\{[^{}]*\}/g, x => x.replace(/\s/g, ''))
        .replace(/(?:#L\d+(?:-L?\d+)?|:\d+(?:[-,]\d+)*)$/, '')
        .replace(/^(?:\.\/|\/(?=[\w@.-]+\/))/, '');
    if(!/^\.?[\w@-][\w@./{},*+-]*$/.test(t)) return [];
    const fromRoot = t.includes('/') && topDirs.has(t.split('/')[0]);
    if(!fromRoot && !(CODE_FILE.test(t) && /[\w@}*-]\.\w+$/.test(t))) return [];
    return expand(t).map(p => ({p, ok: exists(p) || (CODE_FILE.test(p) && exists(`**/${p}`))}));
}

function isDate(s) {
    if(!/^\d{4}-\d{2}-\d{2}$/.test(s)) return false;
    const d = new Date(`${s}T00:00:00Z`);
    return !Number.isNaN(d.getTime()) && d.toISOString().startsWith(s);
}

function decode(s) {
    try {
        return decodeURIComponent(s);
    } catch {
        return s;
    }
}

function check() {
    const linksTo = new Map();
    const usedPictures = new Set();

    for(const file of pages) {
        const text = read(file);
        const {plain, spans, fenced, unclosed} = parts(file);
        const archived = file.startsWith(ARCHIVE);
        const targets = new Set();
        linksTo.set(file, targets);

        // everything after it would go unchecked
        if(unclosed) report(errors, file, unclosed, 'code block that is never closed');

        for(const {line, target} of links(plain)) {
            if(/^(?:[a-z][a-z0-9+.-]*:|\/\/)/i.test(target)) continue;
            const [rawPath, ...rest] = target.split('#');
            const p = decode(rawPath.split('?')[0]);
            const anchor = decode(rest.join('#'));
            const full = !p ? file : path.posix.normalize(
                p.startsWith('/') ? p.slice(1) : path.posix.join(path.posix.dirname(file), p)).replace(/\/$/, '');
            if(full !== '.' && !known.has(full)) {
                report(errors, file, line, `link to a file that doesn't exist: ${target}`);
                continue;
            }
            const page = known.has(`${full}/README.md`) ? `${full}/README.md` : full;
            targets.add(page);
            if(PICTURE.test(full)) usedPictures.add(full);
            if(anchor && page.endsWith('.md') && !anchors(page).has(anchor)) {
                report(errors, file, line, `no heading for the anchor: ${target}`);
            }
        }

        if(archived) {
            if(file !== `${ARCHIVE}README.md` && !/\bArchived\b/.test(text.split('\n', 1)[0])) {
                report(errors, file, 1, 'an archived page starts with a line that says "Archived"');
            }
            continue;
        }
        if(under(file, LEGACY)) continue;

        for(const {line, text: span} of spans) {
            for(const {p, ok} of pathsIn(span)) if(!ok) report(errors, file, line, `path that doesn't exist: ${p}`);
        }

        for(const {line, text: code} of [...spans, ...fenced]) {
            for(const m of code.matchAll(/\bnpm run (?:-\S+ )*([a-z][\w:.-]*)(\*?)/g)) {
                // `npm run test:*` stands for all that start with it
                const ok = m[2] ? Object.keys(scripts).some(k => k.startsWith(m[1])) : Object.hasOwn(scripts, m[1]);
                if(!ok) report(errors, file, line, `no such script: npm run ${m[1]}${m[2]}`);
            }
        }

        if(file.startsWith('docs/')) {
            const h = header(text);
            if(!h) {
                report(errors, file, 1, 'no page header: <!-- audience: … | sources: … | checked: YYYY-MM-DD -->');
                continue;
            }
            if(!h.audience.length || h.audience.some(a => !AUDIENCES.includes(a))) {
                report(errors, file, 1, `audience is one or more of: ${AUDIENCES.join(', ')}`);
            }
            if(!h.sources.length) report(errors, file, 1, 'the page header names no sources');
            for(const p of h.sources.flatMap(expand)) {
                if(!exists(p)) report(errors, file, 1, `source that doesn't exist: ${p}`);
            }
            if(!isDate(h.checked)) report(errors, file, 1, 'checked is a date: YYYY-MM-DD');
            // a day to spare for time zones
            else if(Date.parse(h.checked) > Date.now() + 86400000) report(errors, file, 1, `checked is in the future: ${h.checked}`);
        }
    }

    // Warnings until the old docs are gone (DOCS_PLAN.md, PR 3.7).
    const current = pages.filter(f => f.startsWith('docs/') && !f.startsWith(ARCHIVE) && !under(f, LEGACY));
    if(known.has(INDEX)) {
        const reached = new Set([INDEX]);
        for(const f of reached) for(const t of linksTo.get(f) ?? []) if(linksTo.has(t)) reached.add(t);
        for(const f of current) if(!reached.has(f)) report(warnings, f, 1, `can't be reached from ${INDEX}`);
    }
    for(const f of files) {
        if(f.startsWith('docs/') && !f.startsWith(ARCHIVE) && PICTURE.test(f) && !usedPictures.has(f)) {
            warnings.push(`${f}  picture that no page uses`);
        }
    }

    for(const w of warnings) console.log(`warning  ${w}`);
    for(const e of errors) console.error(`error    ${e}`);
    console.log(`${pages.length} pages: ${errors.length} errors, ${warnings.length} warnings`);
    return errors.length ? 1 : 0;
}

function stale() {
    if(git('rev-parse', '--is-shallow-repository').trim() === 'true') {
        console.log('This clone has no full history, so dates can be wrong: git fetch --unshallow');
    }
    // The day a change reached this branch. Dates are whole days: a change later on the day
    // of the check is missed.
    const last = p => {
        const clean = p.replace(/\/+$/, '');
        const [hash, date] = git('log', '-1', '--first-parent', '-m', '--format=%H %cs', '--',
            `:(glob)${clean}`, `:(glob)${clean}/**`).split('\n')[0].split(' ');
        return {p, hash, date: date ?? ''};
    };
    let count = 0;
    for(const file of pages) {
        const h = header(read(file));
        if(!h || !isDate(h.checked)) continue;
        // changed together with the page: the page was part of that change
        const own = last(file).hash;
        const changed = h.sources.flatMap(expand).map(last).filter(x => x.date > h.checked && x.hash !== own);
        if(!changed.length) continue;
        count++;
        console.log(`${file}  checked ${h.checked}`);
        for(const {p, date} of changed) console.log(`    ${p}  changed ${date}`);
    }
    console.log(count ? `${count} pages to look at` : 'No page is older than its sources');
    return 0;
}

process.exitCode = args.includes('--stale') ? stale() : check();
