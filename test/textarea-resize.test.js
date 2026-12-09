/**
 * Text boxes resize vertically only. The rule lives once in the shared base
 * stylesheet (packages/ui/css/base.css) so every textarea gets it; nothing
 * may widen that to sideways resizing, in a stylesheet, an inline style or a
 * script.
 */
const fs = require('node:fs');
const path = require('node:path');

const ROOT = path.join(__dirname, '..');
function files(dir, exts) {
    return fs.readdirSync(dir, {withFileTypes: true}).flatMap(e => {
        const p = path.join(dir, e.name);
        if(e.isDirectory()) return e.name === 'node_modules' ? [] : files(p, exts);
        return exts.some(x => e.name.endsWith(x)) ? [p] : [];
    });
}
const SOURCES = [
    ...files(path.join(ROOT, 'src'), ['.css', '.js', '.html']),
    ...files(path.join(ROOT, 'packages/ui'), ['.css', '.js']),
];

describe('text boxes', () => {
    test('every textarea resizes vertically, from the shared base stylesheet', () => {
        const base = fs.readFileSync(path.join(ROOT, 'packages/ui/css/base.css'), 'utf8');
        expect(base).toMatch(/(^|\n)textarea\s*\{[^}]*resize:\s*vertical/);
    });

    test('nothing lets a textarea resize sideways', () => {
        const bad = [];
        for(const f of SOURCES) {
            const text = fs.readFileSync(f, 'utf8');
            // CSS and inline styles: resize: both|horizontal|inline; scripts: .style.resize = '…'
            const re = /resize\s*:\s*(both|horizontal|inline)\b|\.style\.resize\s*=\s*['"`](both|horizontal|inline)/g;
            for(const m of text.matchAll(re)) bad.push(`${path.relative(ROOT, f)}: ${m[0]}`);
        }
        expect(bad).toEqual([]);
    });
});
