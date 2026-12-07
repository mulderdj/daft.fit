// Text outdoors: every theme's text colours against its backgrounds at 4.5:1 or more (WCAG AA).
import { readFileSync } from 'node:fs';
import { join } from 'node:path';

const css = readFileSync(join(process.cwd(), 'packages/ui/css/tokens.css'), 'utf8');
const lum = hex => {
    const c = [0, 2, 4].map(i => parseInt(hex.slice(1 + i, 3 + i), 16) / 255).map(x => (x <= 0.03928 ? x / 12.92 : ((x + 0.055) / 1.055) ** 2.4));
    return 0.2126 * c[0] + 0.7152 * c[1] + 0.0722 * c[2];
};
const ratio = (a, b) => { const [x, y] = [lum(a), lum(b)].sort((p, q) => q - p); return (x + 0.05) / (y + 0.05); };

// each block that sets --bg with its colours
const blocks = [...css.matchAll(/\{([^{}]*--bg:\s*#[0-9A-Fa-f]{6}[^{}]*)\}/g)].map(m => Object.fromEntries(
    [...m[1].matchAll(/--([a-z0-9-]+):\s*(#[0-9A-Fa-f]{6})\b/g)].map(([, k, v]) => [k, v])));

test('every theme', () => {
    expect(blocks.length).toBeGreaterThanOrEqual(4);
    for(const b of blocks) {
        for(const text of ['ink', 'muted']) {
            for(const back of ['bg', 'surface', 'surface-2']) {
                if(!b[text] || !b[back]) continue;
                expect({pair: `${text} on ${back} (${b[text]} / ${b[back]})`, ok: ratio(b[text], b[back]) >= 4.5}).toEqual({pair: `${text} on ${back} (${b[text]} / ${b[back]})`, ok: true});
            }
        }
    }
});
