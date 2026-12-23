// Bundles the MCP server (server/mcp) into one file for the KMP desktop app, which puts it in its data
// folder (as electron/write-config.cjs does for the Electron app). Run after a change of server/mcp:
//   npm ci && node scripts/build-kmp-mcp.mjs

import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { build } from 'vite';

const root = path.join(path.dirname(fileURLToPath(import.meta.url)), '..');

await build({
    configFile: false,
    root,
    logLevel: 'warn',
    publicDir: false,
    ssr: {noExternal: true},
    build: {
        ssr: path.join(root, 'server', 'mcp', 'index.mjs'),
        outDir: path.join(root, 'kmp', 'app', 'desktop', 'src', 'main', 'resources'),
        emptyOutDir: false,
        target: 'node20',
        minify: true,
        rollupOptions: {output: {entryFileNames: 'daft-mcp.mjs', codeSplitting: false}},
    },
});
