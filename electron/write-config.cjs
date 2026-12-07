// Copies the app icon next to main.cjs for the desktop app, and bundles the MCP
// server (server/mcp) into one file, which the app puts in its data folder.

const fs = require('node:fs');
const path = require('node:path');

const root = path.join(__dirname, '..');
fs.copyFileSync(path.join(root, 'src', 'images', 'logo', 'logo-512.png'), path.join(__dirname, 'icon.png'));

import('vite').then(({build}) => build({
    configFile: false,
    root,
    logLevel: 'warn',
    publicDir: false,
    ssr: {noExternal: true},
    build: {
        ssr: path.join(root, 'server', 'mcp', 'index.mjs'),
        outDir: __dirname,
        emptyOutDir: false,
        target: 'node20',
        rollupOptions: {output: {entryFileNames: 'daft-mcp.mjs', codeSplitting: false}},
    },
})).catch(e => { console.error(e); process.exit(1); });
