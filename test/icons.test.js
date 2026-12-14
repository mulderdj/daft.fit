/**
 * Branding, icons: every icon comes from the sprite (Material Symbols Rounded
 * plus DAFT.fit's brand glyphs), every icon the markup names exists, the list
 * holds no unused icon, and no emoji stands in for an icon.
 */
const fs = require('node:fs');
const path = require('node:path');

const ROOT = path.join(__dirname, '..');

function files(dir, ext) {
    return fs.readdirSync(dir, {withFileTypes: true}).flatMap(e => {
        const p = path.join(dir, e.name);
        return e.isDirectory() ? files(p, ext) : ext.some(x => e.name.endsWith(x)) ? [p] : [];
    });
}

const SOURCES = [
    path.join(ROOT, 'src/index.html'),
    ...files(path.join(ROOT, 'src/views'), ['.js']),
    ...files(path.join(ROOT, 'src/i18n/locales'), ['.js']),
];
const TEXT = Object.fromEntries(SOURCES.map(f => [path.relative(ROOT, f), fs.readFileSync(f, 'utf8')]));
const LIST = JSON.parse(fs.readFileSync(path.join(ROOT, 'src/icons/icons.json'), 'utf8')).material;
const BRAND = fs.readdirSync(path.join(ROOT, 'src/icons/brand')).filter(f => f.endsWith('.svg')).map(f => f.slice(0, -4));
const MATERIAL = path.join(ROOT, 'node_modules/@material-symbols/svg-400/rounded');

// sensor-icons.js names its icons in a table (ICONS) rather than in markup
const named = text => [
    ...[...text.matchAll(/#icon-([a-z0-9_-]+)/g)].map(m => m[1]),
    ...[...(text.match(/const ICONS = \{([^}]*)\}/)?.[1] ?? '').matchAll(/:\s+'([a-z0-9_-]+)'/g)].map(m => m[1]),
];

// drawings that are not icons: charts, the logo, QR codes
// emblem: the generated challenge badge art, not an icon
const NOT_ICONS = /class="(about__logo|ri-arc__svg|rt-plot|graph--bar-group|emblem|cs-seg-svg|elev-svg|ms-route|ms-profile|rc-svg)|id="moxy-svg"/;

describe('icon sprite', () => {
    test('every listed Material icon exists in the bundled package', () => {
        for(const name of LIST) expect(fs.existsSync(path.join(MATERIAL, `${name}.svg`))).toBe(true);
    });

    test('every icon the markup names is in the sprite', () => {
        const known = new Set([...LIST, ...BRAND]);
        const missing = Object.entries(TEXT).flatMap(([file, text]) =>
            named(text).filter(n => !known.has(n)).map(n => `${file}: ${n}`));
        expect(missing).toEqual([]);
    });

    test('every listed icon is used', () => {
        const used = new Set(Object.values(TEXT).flatMap(named));
        expect(LIST.filter(n => !used.has(n) && n !== 'sensors')).toEqual([]);
    });

    test('no icon is drawn inline outside the sprite', () => {
        const inline = Object.entries(TEXT).flatMap(([file, text]) =>
            [...text.matchAll(/<svg\b[^>]*>(?:(?!<\/svg>)[\s\S])*?<(path|circle|rect|polygon)\b/g)]
                .filter(m => !NOT_ICONS.test(m[0].slice(0, 200)))
                .map(m => `${file}: ${m[0].slice(0, 80).replace(/\s+/g, ' ')}`));
        expect(inline).toEqual([]);
    });

    test('no emoji used as an icon', () => {
        const emoji = /[\u{1F300}-\u{1FAFF}\u{2600}-\u{27BF}]/u;
        // reactions are content the rider sends, not icons: they live in one file
        const found = Object.entries(TEXT).filter(([file, text]) => emoji.test(text) && file !== path.join('src', 'views', 'reactions.js')).map(([file]) => file);
        expect(found).toEqual([]);
    });
});
