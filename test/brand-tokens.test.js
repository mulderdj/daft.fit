/**
 * Branding: the daft palette (dark, light) passes WCAG AA and outdoor passes
 * AAA for every text role; the bundled fonts are the ones the tokens name.
 * Values come from packages/ui/css/tokens.css itself.
 */
const fs = require('node:fs');
const path = require('node:path');

const ROOT = path.join(__dirname, '..');
const TOKENS = fs.readFileSync(path.join(ROOT, 'packages/ui/css/tokens.css'), 'utf8');

function block(selectorStart) {
    const i = TOKENS.indexOf(selectorStart);
    if(i < 0) throw new Error(`no block ${selectorStart}`);
    const body = TOKENS.slice(TOKENS.indexOf('{', i) + 1, TOKENS.indexOf('}', i));
    return Object.fromEntries([...body.matchAll(/--([a-z0-9-]+):\s*([^;]+);/g)].map(m => [m[1], m[2].trim()]));
}

function luminance(hex) {
    const c = [1, 3, 5].map(i => parseInt(hex.slice(i, i + 2), 16) / 255)
        .map(x => (x <= 0.03928 ? x / 12.92 : ((x + 0.055) / 1.055) ** 2.4));
    return 0.2126 * c[0] + 0.7152 * c[1] + 0.0722 * c[2];
}
function contrast(a, b) {
    const [hi, lo] = [luminance(a), luminance(b)].sort((x, y) => y - x);
    return (hi + 0.05) / (lo + 0.05);
}

const MODES = {
    dark:    {block: block(':root,\nbody,\nbody.dark-theme'), text: 4.5},
    light:   {block: block('body.white-theme {'), text: 4.5},
    outdoor: {block: block('body.outdoor-theme,'), text: 7},
};

describe('daft palette contrast', () => {
    for(const [mode, {block: t, text}] of Object.entries(MODES)) {
        for(const role of ['ink', 'muted', 'accent', 'link', 'good', 'warn', 'danger']) {
            test(`${mode}: ${role} on bg and surface ≥ ${text}:1`, () => {
                expect(contrast(t[role], t.bg)).toBeGreaterThanOrEqual(text);
                expect(contrast(t[role], t.surface)).toBeGreaterThanOrEqual(text);
            });
        }
        for(const [on, bg] of [['on-accent', 'accent'], ['on-warn', 'warn'], ['on-danger', 'danger']]) {
            test(`${mode}: ${on} on ${bg} ≥ 4.5:1`, () => {
                expect(contrast(t[on], t[bg])).toBeGreaterThanOrEqual(4.5);
            });
        }
        test(`${mode}: control borders ≥ 3:1`, () => {
            expect(contrast(t['border-control'], t.bg)).toBeGreaterThanOrEqual(3);
            expect(contrast(t['border-control'], t.surface)).toBeGreaterThanOrEqual(3);
        });
    }

    test('the dark accent is the logo blue', () => {
        expect(MODES.dark.block.accent).toBe('#0099CC');
    });
});

describe('bundled fonts', () => {
    const faces = [...TOKENS.matchAll(/font-family: '([^']+)';[^}]*?src: url\('\.\.\/fonts\/([^']+)'\)/g)];

    test('every @font-face file exists, and only woff2 from the bundle', () => {
        expect(faces.length).toBeGreaterThan(0);
        for(const [, , file] of faces) {
            expect(file).toMatch(/\.woff2$/);
            expect(fs.existsSync(path.join(ROOT, 'packages/ui/fonts', file))).toBe(true);
        }
    });

    test('the text, number and mono tokens name bundled families', () => {
        const families = new Set(faces.map(f => f[1]));
        for(const token of ['font-text', 'font-num', 'font-mono']) {
            const first = TOKENS.match(new RegExp(`--${token}:\\s*'([^']+)'`))[1];
            expect(families.has(first)).toBe(true);
        }
    });

    test('no font is loaded from a CDN', () => {
        const css = ['packages/ui/css', 'src/css'].flatMap(dir => fs.readdirSync(path.join(ROOT, dir))
            .filter(f => f.endsWith('.css')).map(f => fs.readFileSync(path.join(ROOT, dir, f), 'utf8')));
        const html = fs.readFileSync(path.join(ROOT, 'src/index.html'), 'utf8');
        for(const text of [...css, html]) expect(text).not.toMatch(/fonts\.(googleapis|gstatic)\.com/);
    });
});

describe('readiness colours', () => {
    const read = f => fs.readFileSync(path.join(ROOT, f), 'utf8');
    const STATES = ['ready', 'take-care', 'rest'];

    test('one token per state, from the good, warn and danger roles', () => {
        const sport = read('packages/ui/css/tokens-sport.css');
        const roles = {'ready': 'good', 'take-care': 'warn', 'rest': 'danger'};
        for(const s of STATES) expect(sport).toMatch(new RegExp(`--readiness-${s}:\\s*var\\(--${roles[s]}\\)`));
    });

    test('the Feed card, the Ride note and the Progress chip use them, not the roles', () => {
        const rules = [read('src/css/training.css'), read('src/views/readiness-note.css')].join('\n')
            .match(/\.(rd|rn|readiness-chip)[^{]*\{[^}]*\}/g);
        const text = rules.join('\n');
        for(const s of STATES) expect(text).toContain(`var(--readiness-${s})`);
        expect(text).not.toMatch(/--(rd|rn)-color:\s*var\(--(good|warn|danger)\)/);
    });
});
