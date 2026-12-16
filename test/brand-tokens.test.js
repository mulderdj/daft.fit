/**
 * Branding: the daft palette (dark, light) passes WCAG AA and outdoor passes
 * AAA for every text role; the bundled fonts are the ones the tokens name.
 * Values come from packages/ui/css/tokens.css itself.
 */
const fs = require('node:fs');
const path = require('node:path');

const ROOT = path.join(__dirname, '..');
// line ends as written on any machine
const TOKENS = fs.readFileSync(path.join(ROOT, 'packages/ui/css/tokens.css'), 'utf8').replace(/\r\n/g, '\n');
const SPORT = fs.readFileSync(path.join(ROOT, 'packages/ui/css/tokens-sport.css'), 'utf8').replace(/\r\n/g, '\n');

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

// every light and outdoor block: its tokens
const lightPalettes = () => [...TOKENS.matchAll(/\{([^{}]*?color-scheme: light;[^{}]*?)\}/g)]
    .map(m => Object.fromEntries([...m[1].matchAll(/--([a-z0-9-]+):\s*([^;]+);/g)].map(x => [x[1], x[2].trim()])));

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

    // charts in light themes: brighter twins, 3:1 on white cards (WCAG non-text), in every light block
    test('light and outdoor: every chart twin ≥ 3:1 on the surface', () => {
        const lightBlocks = [...TOKENS.matchAll(/\{([^{}]*?color-scheme: light;[^{}]*?)\}/g)].map(m => m[1]);
        expect(lightBlocks.length).toBeGreaterThan(10);
        const sport = [...SPORT.matchAll(/--chart-[a-z0-9-]+:\s*(#[0-9A-Fa-f]{6});/g)].map(m => m[1]);
        expect(sport.length).toBeGreaterThanOrEqual(10);
        for(const body of lightBlocks) {
            const twins = [...body.matchAll(/--chart-([a-z]+):\s*(#[0-9A-Fa-f]{6});/g)];
            expect(twins.length).toBe(4);
            const surface = body.match(/--surface:\s*(#[0-9A-Fa-f]{6});/)[1];
            for(const [, , hex] of twins) expect(contrast(hex, surface)).toBeGreaterThanOrEqual(3);
        }
        for(const hex of sport) expect(contrast(hex, '#FFFFFF')).toBeGreaterThanOrEqual(3);
    });

    // solid areas (buttons, stripes, dots) use the twins too, in every palette's light and outdoor block
    test('light and outdoor: text on a solid area, and text on its own tint, ≥ 4.5:1', () => {
        const mix = (a, b, p) => '#' + [1, 3, 5].map(i => Math.round(parseInt(a.slice(i, i + 2), 16) * p + parseInt(b.slice(i, i + 2), 16) * (1 - p)).toString(16).padStart(2, '0')).join('');
        for(const t of lightPalettes()) {
            for(const role of ['accent', 'good', 'warn', 'danger']) {
                const on = role === 'danger' ? t['on-danger'] : t['on-chart'];
                expect(contrast(on, t[`chart-${role}`])).toBeGreaterThanOrEqual(4.5);
                expect(contrast(t[role], mix(t[`chart-${role}`], t.surface, 0.15))).toBeGreaterThanOrEqual(4.5);
            }
        }
    });

    // OKLab distance × 100; the second number for riders with deutan vision (Machado et al. 2009)
    test('light and outdoor: accent, good, warn and danger stay apart, also for colour-blind riders', () => {
        const lin = hex => [1, 3, 5].map(i => parseInt(hex.slice(i, i + 2), 16) / 255).map(v => (v <= 0.04045 ? v / 12.92 : ((v + 0.055) / 1.055) ** 2.4));
        const mul = (m, v) => m.map(r => r[0] * v[0] + r[1] * v[1] + r[2] * v[2]);
        const DEUTAN = [[0.367322, 0.860646, -0.227968], [0.280085, 0.672501, 0.047413], [-0.011820, 0.042940, 0.968881]];
        const lab = rgb => mul([[0.2104542553, 0.7936177850, -0.0040720468], [1.9779984951, -2.4285922050, 0.4505937099], [0.0259040371, 0.7827717662, -0.8086757660]],
            mul([[0.4122214708, 0.5363325363, 0.0514459929], [0.2119034982, 0.6806995451, 0.1073969566], [0.0883024619, 0.2817188376, 0.6299787005]], rgb).map(v => Math.cbrt(Math.max(0, v))));
        const apart = (a, b) => 100 * Math.hypot(...a.map((v, k) => v - b[k]));
        for(const t of lightPalettes()) {
            const rgb = ['accent', 'good', 'warn', 'danger'].map(role => lin(t[`chart-${role}`]));
            const deutan = rgb.map(c => mul(DEUTAN, c).map(v => Math.min(1, Math.max(0, v))));
            for(let i = 0; i < 4; i++) for(let j = i + 1; j < 4; j++) {
                expect(apart(lab(rgb[i]), lab(rgb[j]))).toBeGreaterThanOrEqual(9);
                expect(apart(lab(deutan[i]), lab(deutan[j]))).toBeGreaterThanOrEqual(7);
            }
        }
    });

    test('the dark accent is the logo blue', () => {
        expect(MODES.dark.block.accent).toBe('#0099CC');
    });
});

// Colour-blind riders: power zones simulated for protan, deutan and tritan vision
// (Machado et al. 2009, full severity) stay apart from one another (CIE76 ΔE in Lab).
describe('power zones for colour-blind riders', () => {
    const CVD = {
        normal: [[1, 0, 0], [0, 1, 0], [0, 0, 1]],
        protan: [[0.152286, 1.052583, -0.204868], [0.114503, 0.786281, 0.099216], [-0.003882, -0.048116, 1.051998]],
        deutan: [[0.367322, 0.860646, -0.227968], [0.280085, 0.672501, 0.047413], [-0.011820, 0.042940, 0.968881]],
        tritan: [[1.255528, -0.076749, -0.178779], [-0.078411, 0.930809, 0.147602], [0.004733, 0.691367, 0.303900]],
    };
    const lin = v => (v <= 0.04045 ? v / 12.92 : ((v + 0.055) / 1.055) ** 2.4);
    const gam = v => { v = Math.max(0, Math.min(1, v)); return v <= 0.0031308 ? 12.92 * v : 1.055 * v ** (1 / 2.4) - 0.055; };
    function lab(hex, m) {
        const c = [1, 3, 5].map(i => lin(parseInt(hex.slice(i, i + 2), 16) / 255));
        const [r, g, b] = m.map(row => lin(gam(row[0] * c[0] + row[1] * c[1] + row[2] * c[2])));
        const x = (0.4124 * r + 0.3576 * g + 0.1805 * b) / 0.95047, y = 0.2126 * r + 0.7152 * g + 0.0722 * b, z = (0.0193 * r + 0.1192 * g + 0.9505 * b) / 1.08883;
        const f = t => (t > 0.008856 ? Math.cbrt(t) : 7.787 * t + 16 / 116);
        return [116 * f(y) - 16, 500 * (f(x) - f(y)), 200 * (f(y) - f(z))];
    }
    const zonesIn = (start, prefix = '--zone-') => {
        const i = SPORT.indexOf(start);
        const body = SPORT.slice(SPORT.indexOf('{', i) + 1, SPORT.indexOf('}', i));
        return [1, 2, 3, 4, 5, 6, 7].map(n => body.match(new RegExp(`${prefix}${n}:\\s*(#[0-9A-Fa-f]{6});`))[1]);
    };
    const sets = {
        'dark': [zonesIn('body.dark-theme {'), 20],
        'light (text)': [zonesIn('body.white-theme,'), 15],
        'light (charts)': [zonesIn('body.white-theme,', '--chart-zone-'), 12],
    };
    for(const [name, [zones, min]] of Object.entries(sets)) {
        for(const [vision, m] of Object.entries(CVD)) {
            test(`${name}, ${vision} vision: every two zones at least ΔE ${min} apart`, () => {
                const L = zones.map(h => lab(h, m));
                for(let i = 0; i < 7; i++) for(let j = i + 1; j < 7; j++) {
                    expect(Math.hypot(...L[i].map((v, k) => v - L[j][k]))).toBeGreaterThanOrEqual(min);
                }
            });
        }
    }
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
