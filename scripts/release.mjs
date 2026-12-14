// npm run release [-- --only web,android,linux,windows] [--sums-only]
//
// Every build from one version (package.json) into release/<version>/:
//
//   web      the web app served by Caddy: Docker image daft-fit
//            (docker-compose.yml), saved as a .tar.gz
//   android  the debug APK (npm run android:apk); with DAFT_ANDROID_RELEASE=1 the
//            release APK instead (same key, so it updates a dev build)
//   linux    the AppImage, and an .rpm when rpmbuild is installed
//   windows  a portable .exe and a zip (built with Wine); on Windows (CI)
//            also the installer
//
// Dev builds: debug APK, unsigned desktop apps.
// Afterwards: SHA256SUMS and BUILD.txt (version, commit, date).
// --sums-only: no builds, only those two for the files already there (CI
// gathers the jobs' files, then runs this; .github/workflows/builds.yml).

import { execSync, spawnSync } from 'node:child_process';
import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';
import { fileURLToPath } from 'node:url';

const ROOT = path.join(path.dirname(fileURLToPath(import.meta.url)), '..');
const ALL = ['web', 'android', 'linux', 'windows'];
const pkg = JSON.parse(fs.readFileSync(path.join(ROOT, 'package.json'), 'utf8'));
const version = pkg.version;
const OUT = path.join(ROOT, 'release', version);
const BUILDER = path.join(ROOT, 'release', '.builder');
const rawReleaseMode = (process.env.DAFT_RELEASE_MODE ?? '').trim();
const releaseMode = rawReleaseMode === '' ? 'dev' : rawReleaseMode;
if(releaseMode !== 'dev' && releaseMode !== 'release') {
    console.error(`Invalid DAFT_RELEASE_MODE "${releaseMode}" (use "release" or "dev")`);
    process.exit(2);
}

const arg = process.argv.indexOf('--only');
const sumsOnly = process.argv.includes('--sums-only');
const only = sumsOnly ? [] : arg > 0 ? process.argv[arg + 1].split(',').map(s => s.trim()).filter(Boolean) : ALL;
const unknown = only.filter(t => !ALL.includes(t));
if(unknown.length) { console.error(`Unknown build: ${unknown.join(', ')} (use ${ALL.join(', ')})`); process.exit(2); }

const run = (cmd, env = {}) => {
    console.log(`\n$ ${cmd}`);
    execSync(cmd, {cwd: ROOT, stdio: 'inherit', env: {...process.env, ...env}});
};
const has = cmd => spawnSync('sh', ['-c', `command -v ${cmd}`]).status === 0;
const name = rest => `daft-fit-${version}-${rest}`;
const copy = (from, to) => { fs.copyFileSync(from, path.join(OUT, to)); console.log(`  -> release/${version}/${to}`); };
const fromBuilder = re => fs.readdirSync(BUILDER).filter(f => re.test(f) && f.includes(version)).map(f => path.join(BUILDER, f));

fs.mkdirSync(OUT, {recursive: true});
const done = [];

function dockerSave(images, file) {
    for(const img of images) run(`docker tag ${img} ${img}:${version}`);
    run(`docker save ${images.map(i => `${i}:${version}`).join(' ')} | gzip -1 > "${path.join(OUT, file)}"`);
    console.log(`  -> release/${version}/${file}`);
}

const builds = {
    web() {
        run('docker compose build');
        dockerSave(['daft-fit'], name('web-docker.tar.gz'));
        copy(path.join(ROOT, 'docker-compose.yml'), 'docker-compose.yml');
    },
    android() {
        if(process.env.DAFT_ANDROID_RELEASE === '1' || releaseMode === 'release') {
            run('npm run -s android:apk:release');
            copy(path.join(ROOT, 'android/app/build/outputs/apk/release/app-release.apk'), name('android.apk'));
            return;
        }
        run('npm run -s android:apk');
        copy(path.join(ROOT, 'android/app/build/outputs/apk/debug/app-debug.apk'), name('android-debug.apk'));
    },
    linux() {
        const targets = has('rpmbuild') ? 'AppImage rpm' : 'AppImage';
        if(!has('rpmbuild')) console.log('(no rpmbuild: AppImage only; `sudo dnf install rpm-build` adds the .rpm)');
        run(`vite build && node electron/write-config.cjs && electron-builder --linux ${targets} --x64 --publish never`);
        for(const f of fromBuilder(/linux-x86_64\.(AppImage|rpm)$/)) copy(f, path.basename(f));
    },
    windows() {
        if(releaseMode === 'release' && !process.env.CSC_LINK) {
            console.warn('Warning: DAFT_RELEASE_MODE=release without CSC_LINK — Windows artifacts will be unsigned.');
        }
        // a wineserver left from an earlier run makes every wine call hang
        // the installer only on Windows: making its uninstaller fails under Wine
        const targets = process.platform === 'win32' ? 'nsis portable zip' : 'portable zip';
        spawnSync('wineserver', ['-k']);
        try {
            run(`vite build && node electron/write-config.cjs && electron-builder --win ${targets} --x64 --publish never`);
        } finally {
            spawnSync('wineserver', ['-k']);
        }
        for(const f of fromBuilder(/windows-x64(-portable|-setup)?\.(exe|zip)$/)) copy(f, path.basename(f));
    },
};

for(const t of ALL.filter(x => only.includes(x))) {
    console.log(`\n=== ${t} ===`);
    builds[t]();
    done.push(t);
}

// checksums and what this is
const IGNORED_META = new Set(['SHA256SUMS', 'SHA256SUMS.asc', 'BUILD.txt']);
const files = fs.readdirSync(OUT, {withFileTypes: true}).filter(e => e.isFile() && !IGNORED_META.has(e.name)).map(e => e.name).sort();
const sums = files.map(f => `${crypto.createHash('sha256').update(fs.readFileSync(path.join(OUT, f))).digest('hex')}  ${f}`);
const sumsPath = path.join(OUT, 'SHA256SUMS');
fs.writeFileSync(sumsPath, sums.join('\n') + '\n');
const gpgKey = (process.env.DAFT_GPG_KEY ?? '').trim();
if(gpgKey) {
    const ascPath = path.join(OUT, 'SHA256SUMS.asc');
    const signed = spawnSync('gpg', ['--batch', '--yes', '--armor', '--detach-sign', '--local-user', gpgKey, '--output', ascPath, sumsPath], {stdio: 'inherit'});
    if(signed.status !== 0) {
        console.error(`Failed to sign ${sumsPath} with GPG key "${gpgKey}"`);
        process.exit(signed.status || 1);
    }
}
const commit = execSync('git rev-parse --short HEAD', {cwd: ROOT}).toString().trim();
const dirty = execSync('git status --porcelain', {cwd: ROOT}).toString().trim() ? ' (with uncommitted changes)' : '';
fs.writeFileSync(path.join(OUT, 'BUILD.txt'), [
    releaseMode === 'release' ? `DAFT.fit ${version}` : `DAFT.fit ${version} (dev build)`,
    `commit ${commit}${dirty}, built ${new Date().toISOString()}`,
    sumsOnly ? `files: ${files.length} (see SHA256SUMS)` : `this run built: ${done.join(", ")} (earlier runs may have left more files: see SHA256SUMS)`,
    '',
    'web:     docker load < daft-fit-*-web-docker.tar.gz; docker compose up -d',
].filter(l => l !== null).join('\n') + '\n');

console.log(`\nrelease/${version}/`);
for(const f of fs.readdirSync(OUT).sort()) console.log(`  ${f}  ${(fs.statSync(path.join(OUT, f)).size / 1048576).toFixed(1)} MB`);
