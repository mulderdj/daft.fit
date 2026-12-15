// The cascade layers' order is declared in each HTML entry before any
// stylesheet. In a build a lazily loaded page stylesheet can be attached ahead
// of the main one, and the first file that names a layer ranks it lowest: page
// styles then lost to component styles (the rider pill's photo moved off centre).
import { readFileSync } from 'node:fs';

const ORDER = readFileSync('packages/ui/css/tokens.css', 'utf8').match(/@layer ([a-z, -]+);/)[1];

describe.each(['src/index.html', 'src/background.html'])('%s', (file) => {
    const html = readFileSync(file, 'utf8');

    test('declares the layer order of tokens.css', () => {
        expect(html).toContain(`<style>@layer ${ORDER};</style>`);
    });

    test('before any stylesheet or script', () => {
        const at = html.indexOf('@layer ');
        const first = html.search(/<link[^>]*stylesheet|<script/);
        expect(first === -1 || at < first).toBe(true);
    });
});
