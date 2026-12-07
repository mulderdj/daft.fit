#!/usr/bin/env node
//
// DAFT.fit's MCP server over stdio, for an AI app on the rider's computer
// (Claude Code, Gemini CLI, LM Studio, ...):
//
//   DAFT_MCP_TOKEN=dft_... node server/mcp/index.mjs
//
// DAFT_MCP_TOKEN is a key from the desktop app: Account, AI Access. The app
// must be open. DAFT_DATA_DIR: the app's data folder, if it isn't the usual one.
//

import { serveStdio, StdioServerTransport } from '@modelcontextprotocol/server/stdio';
import { createClient } from './client.mjs';
import { createServer } from './server.mjs';

// stdout carries the protocol only
for(const k of ['log', 'info', 'debug']) console[k] = (...args) => console.error(...args);

const token = process.env.DAFT_MCP_TOKEN;
const dataDir = process.env.DAFT_DATA_DIR || undefined;
delete process.env.DAFT_MCP_TOKEN;

if(!token) {
    console.error('Set DAFT_MCP_TOKEN to a key from the DAFT.fit desktop app: Account, AI Access.');
    process.exit(2);
}

const call = createClient({token, dataDir});
serveStdio(() => createServer(call), {
    transport: new StdioServerTransport(),
    onerror: e => console.error(':mcp', e?.message),
});
console.error(':mcp DAFT.fit MCP server on stdio');
