// Builds the icon sprite: the Material Symbols Rounded icons listed in
// src/icons/icons.json (from @material-symbols/svg-400, bundled, no network)
// and DAFT.fit's own glyphs in src/icons/brand. Every icon is a <symbol
// id="icon-NAME">; markup uses <svg><use href="#icon-NAME"></use></svg>.

import fs from 'node:fs';
import path from 'node:path';
import { createRequire } from 'node:module';

const require = createRequire(import.meta.url);

function symbol(id, svg) {
    const open = svg.match(/<svg\b[^>]*>/)[0];
    const viewBox = open.match(/viewBox="([^"]+)"/)[1];
    const inner = svg.slice(svg.indexOf(open) + open.length, svg.lastIndexOf('</svg>'))
        .replace(/\s(id|style)="[^"]*"/g, ' ')
        .replace(/\s+/g, ' ')
        .trim();
    return `<symbol id="icon-${id}" viewBox="${viewBox}">${inner}</symbol>`;
}

export function iconNames(root) {
    const list = JSON.parse(fs.readFileSync(path.join(root, 'src', 'icons', 'icons.json'), 'utf8'));
    const brand = fs.readdirSync(path.join(root, 'src', 'icons', 'brand')).filter(f => f.endsWith('.svg')).map(f => f.slice(0, -4)).sort();
    return {material: list.material, brand};
}

export function buildSprite(root) {
    const {material, brand} = iconNames(root);
    const dir = path.join(path.dirname(require.resolve('@material-symbols/svg-400/package.json')), 'rounded');
    const symbols = [
        ...material.map(name => symbol(name, fs.readFileSync(path.join(dir, `${name}.svg`), 'utf8'))),
        ...brand.map(name => symbol(name, fs.readFileSync(path.join(root, 'src', 'icons', 'brand', `${name}.svg`), 'utf8'))),
    ];
    return `<svg xmlns="http://www.w3.org/2000/svg" style="display: none;" aria-hidden="true">${symbols.join('')}</svg>`;
}

export const SPRITE_MARKER = /<!-- daft:icon-sprite[^>]*-->/;
