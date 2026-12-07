#!/usr/bin/env node
//
// Renders every app icon and splash from the brand SVGs in src/images/logo
// (cut from docs/superpowers/assets/branding/daft-logos-2026-12-07.pdf), then
// checks the Android adaptive icon stays inside its safe zone.
//
//   node scripts/brand-icons.mjs           render everything, then check
//   node scripts/brand-icons.mjs --check   only check the committed files
//
// Browser: CHROME_PATH, else Playwright's default Chromium.

import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { chromium } from 'playwright-core';

const ROOT = path.join(path.dirname(fileURLToPath(import.meta.url)), '..');
const LOGO = path.join(ROOT, 'src', 'images', 'logo');
const RES = path.join(ROOT, 'android', 'app', 'src', 'main', 'res');
const BG = '#101112';          // --bg of the daft palette, dark
const TILE = '#1A1B1D';        // flat tile of the small mark

const svg = name => fs.readFileSync(path.join(LOGO, `${name}.svg`), 'utf8');
const pngSize = file => { const b = fs.readFileSync(file); return [b.readUInt32BE(16), b.readUInt32BE(20)]; };

// One layer: an SVG placed in a box (fractions of the canvas), with an optional colour.
const layer = (name, {x = 0, y = 0, w = 1, h = 1, color = '', round = false} = {}) =>
    `<div style="position:absolute;left:${x * 100}%;top:${y * 100}%;width:${w * 100}%;height:${h * 100}%;color:${color}">` +
    svg(name).replace('<svg ', `<svg preserveAspectRatio="xMidYMid meet" style="display:block;width:100%;height:100%${round ? ';border-radius:50%' : ''}" `) +
    '</div>';

async function render(page, file, width, height, layers, {bg = 'transparent', circle = false} = {}) {
    await page.setViewportSize({width, height});
    await page.setContent(`<html><body style="margin:0"><div style="position:relative;width:${width}px;height:${height}px;background:${bg};overflow:hidden${circle ? ';border-radius:50%' : ''}">${layers.join('')}</div></body></html>`);
    fs.mkdirSync(path.dirname(file), {recursive: true});
    await page.screenshot({path: file, omitBackground: true});
}

// .ico and .icns hold PNGs as they are (Windows Vista+, macOS 10.7+).
function writeIco(file, pngs) {
    const head = Buffer.alloc(6 + 16 * pngs.length);
    head.writeUInt16LE(0, 0); head.writeUInt16LE(1, 2); head.writeUInt16LE(pngs.length, 4);
    let offset = head.length;
    pngs.forEach(([size, data], i) => {
        const e = 6 + 16 * i;
        head.writeUInt8(size >= 256 ? 0 : size, e); head.writeUInt8(size >= 256 ? 0 : size, e + 1);
        head.writeUInt16LE(1, e + 4); head.writeUInt16LE(32, e + 6);
        head.writeUInt32LE(data.length, e + 8); head.writeUInt32LE(offset, e + 12);
        offset += data.length;
    });
    fs.writeFileSync(file, Buffer.concat([head, ...pngs.map(([, d]) => d)]));
}
function writeIcns(file, entries) {
    const chunks = entries.map(([type, data]) => {
        const h = Buffer.alloc(8); h.write(type, 0, 'ascii'); h.writeUInt32BE(data.length + 8, 4);
        return Buffer.concat([h, data]);
    });
    const h = Buffer.alloc(8); h.write('icns', 0, 'ascii');
    h.writeUInt32BE(8 + chunks.reduce((n, c) => n + c.length, 0), 4);
    fs.writeFileSync(file, Buffer.concat([h, ...chunks]));
}

// Android adaptive icon: 108 dp canvas, launcher masks show at least the
// centre 66 dp circle. The mark's box is 54 dp so its far dots stay inside.
const FG = {x: 27 / 108, y: 27 / 108, w: 54 / 108, h: 54 / 108};
const DENSITY = {mdpi: 1, hdpi: 1.5, xhdpi: 2, xxhdpi: 3, xxxhdpi: 4};

async function renderAll(page) {
    const tmp = fs.mkdtempSync(path.join(ROOT, '.brand-'));
    try {
        // Web favicons and apple-touch icon
        fs.copyFileSync(path.join(LOGO, 'mark-small.svg'), path.join(ROOT, 'src', 'favicon.svg'));
        for(const s of [16, 32, 64]) await render(page, path.join(ROOT, 'src', `favicon-${s}.png`), s, s, [layer('mark-small')]);
        await render(page, path.join(ROOT, 'src', 'favicon-180.png'), 180, 180, [layer('mark')], {bg: BG});

        // PWA
        for(const s of [192, 512, 1024]) await render(page, path.join(LOGO, `logo-${s}.png`), s, s, [layer('mark')]);
        await render(page, path.join(LOGO, 'logo-maskable-512.png'), 512, 512,
            [layer('mark-texture', {x: -0.1, y: -0.1, w: 1.2, h: 1.2}), layer('mark-glyph', {x: 0.2, y: 0.2, w: 0.6, h: 0.6, color: '#FFFFFF'})], {bg: TILE});

        // Desktop: .ico (small sizes from the simple mark), .icns
        const ico = [];
        for(const s of [16, 24, 32, 48, 64, 128, 256]) {
            const f = path.join(tmp, `ico-${s}.png`);
            await render(page, f, s, s, [layer(s <= 48 ? 'mark-small' : 'mark')]);
            ico.push([s, fs.readFileSync(f)]);
        }
        writeIco(path.join(LOGO, 'icon.ico'), ico);
        const icns = [];
        for(const [type, s] of [['icp4', 16], ['icp5', 32], ['icp6', 64], ['ic07', 128], ['ic08', 256], ['ic09', 512], ['ic10', 1024]]) {
            const f = path.join(tmp, `icns-${s}.png`);
            await render(page, f, s, s, [layer(s <= 32 ? 'mark-small' : 'mark')]);
            icns.push([type, fs.readFileSync(f)]);
        }
        writeIcns(path.join(LOGO, 'icon.icns'), icns);

        // Android launcher: legacy, round, adaptive foreground/background/monochrome
        for(const [dir, k] of Object.entries(DENSITY)) {
            const m = path.join(RES, `mipmap-${dir}`);
            const legacy = Math.round(48 * k), full = Math.round(108 * k);
            await render(page, path.join(m, 'ic_launcher.png'), legacy, legacy, [layer('mark')]);
            await render(page, path.join(m, 'ic_launcher_round.png'), legacy, legacy,
                [layer('mark-texture', {x: -0.1, y: -0.1, w: 1.2, h: 1.2}), layer('mark-glyph', {x: 0.17, y: 0.17, w: 0.66, h: 0.66, color: '#FFFFFF'})], {bg: TILE, circle: true});
            await render(page, path.join(m, 'ic_launcher_foreground.png'), full, full, [layer('mark-glyph', {...FG, color: '#FFFFFF'})]);
            await render(page, path.join(m, 'ic_launcher_background.png'), full, full, [layer('mark-texture', {x: -0.2, y: -0.2, w: 1.4, h: 1.4})], {bg: TILE});
            await render(page, path.join(m, 'ic_launcher_monochrome.png'), full, full, [layer('mark-mono', {...FG, color: '#FFFFFF'})]);
        }

        // Android splash: the mark on the dark background, same sizes as before
        for(const dir of fs.readdirSync(RES).filter(d => d.startsWith('drawable'))) {
            const f = path.join(RES, dir, 'splash.png');
            if(!fs.existsSync(f)) continue;
            const [w, h] = pngSize(f);
            const side = Math.round(Math.min(w, h) * 0.32);
            const box = {x: (w - side) / 2 / w, y: (h - side) / 2 / h, w: side / w, h: side / h};
            await render(page, f, w, h, [layer('mark', box)], {bg: BG});
        }
    } finally {
        fs.rmSync(tmp, {recursive: true, force: true});
    }
}

// Every opaque pixel of the adaptive foreground and monochrome layers must sit
// inside the 66 dp safe circle (of 108 dp), so no launcher mask cuts a dot.
async function checkSafeZone(page) {
    const failures = [];
    for(const dir of Object.keys(DENSITY)) {
        for(const name of ['ic_launcher_foreground', 'ic_launcher_monochrome']) {
            const file = path.join(RES, `mipmap-${dir}`, `${name}.png`);
            const data = fs.readFileSync(file).toString('base64');
            const outside = await page.evaluate(async src => {
                const img = new Image(); img.src = `data:image/png;base64,${src}`; await img.decode();
                const c = document.createElement('canvas'); c.width = img.width; c.height = img.height;
                const g = c.getContext('2d'); g.drawImage(img, 0, 0);
                const {data} = g.getImageData(0, 0, c.width, c.height);
                const r = c.width * 33 / 108, cx = c.width / 2, cy = c.height / 2;
                let n = 0;
                for(let y = 0; y < c.height; y++) for(let x = 0; x < c.width; x++) {
                    if(data[(y * c.width + x) * 4 + 3] > 24 && Math.hypot(x + 0.5 - cx, y + 0.5 - cy) > r) n++;
                }
                return n;
            }, data);
            if(outside) failures.push(`${dir}/${name}.png: ${outside} pixels outside the 66 dp safe zone`);
        }
    }
    return failures;
}

const browser = await chromium.launch({executablePath: process.env.CHROME_PATH || undefined});
try {
    const page = await browser.newPage();
    if(!process.argv.includes('--check')) await renderAll(page);
    const failures = await checkSafeZone(page);
    if(failures.length) { console.error(failures.join('\n')); process.exitCode = 1; }
    else console.log('Android adaptive icon: foreground and monochrome inside the safe zone at every density.');
} finally {
    await browser.close();
}
