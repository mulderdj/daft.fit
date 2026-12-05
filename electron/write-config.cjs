// Copies the app icon next to main.cjs for the desktop app.

const fs = require('node:fs');
const path = require('node:path');

const root = path.join(__dirname, '..');
fs.copyFileSync(path.join(root, 'src', 'images', 'logo', 'logo-512.png'), path.join(__dirname, 'icon.png'));
