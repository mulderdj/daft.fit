// Writes electron/server.json: the account server the desktop app talks to,
// from SOIGNEUR_SERVER, else .env SOIGNEUR_HOST (https://<host>:8443).
// Also copies the app icon next to main.cjs.

const fs = require('node:fs');
const path = require('node:path');

const root = path.join(__dirname, '..');
let origin = process.env.SOIGNEUR_SERVER ?? '';
if(!origin) {
    try {
        const host = fs.readFileSync(path.join(root, '.env'), 'utf8').match(/^SOIGNEUR_HOST=(.+)$/m)?.[1]?.trim();
        if(host) origin = `https://${host}:8443`;
    } catch(_) { /* no .env */ }
}
fs.writeFileSync(path.join(__dirname, 'server.json'), JSON.stringify({origin}, null, 2) + '\n');
fs.copyFileSync(path.join(root, 'src', 'images', 'logo', 'logo-512.png'), path.join(__dirname, 'icon.png'));
console.log(`desktop app: account server ${origin || '(none)'}`);
