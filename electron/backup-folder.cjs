// The desktop app's backup folder (docs/superpowers/spec-encrypted-backup.md).
//
//   backup:folder        -> path | null          the chosen folder, or the default once one was written
//   backup:pick          -> path | null          system folder dialog
//   backup:open(name)    -> id                   starts <name>.part
//   backup:chunk(id, u8) / backup:close(id) / backup:abort(id)
//   backup:list          -> names                only backup file names
//   backup:remove(name)
//
// The page only ever names files that match BACKUP_NAME; it never sends a path.
// The default folder is Documents/DAFT.fit Backups. Files are written 0600 and
// renamed into place on close, so a half-written backup never looks finished.

const fs = require('node:fs');
const fsp = fs.promises;
const path = require('node:path');
const crypto = require('node:crypto');

const BACKUP_NAME = /^daft-[a-z0-9-]+-[0-9a-f]{8}-\d{4}-\d{2}-\d{2}-\d{6}(-before-restore)?\.daftbackup$/;
const MAX_CHUNK = 8 * 1024 * 1024;

function createBackupFolder({ app, dialog, isTrusted, configFile, defaultDir }) {
    const config = configFile ?? path.join(app.getPath('userData'), 'backup-folder.json');
    const fallback = defaultDir ?? path.join(app.getPath('documents'), 'DAFT.fit Backups');
    const open = new Map();   // id -> {fh, tmp, final, owner, chain, closed}
    const watchedSenders = new WeakSet();

    const chosen = () => {
        try {
            const dir = JSON.parse(fs.readFileSync(config, 'utf8')).dir;
            return typeof dir === 'string' && path.isAbsolute(dir) ? dir : null;
        } catch (_) { return null; }
    };
    const dir = () => chosen() ?? fallback;
    const save = d => {
        fs.mkdirSync(path.dirname(config), { recursive: true });
        fs.writeFileSync(config, JSON.stringify({ dir: d }) + '\n', { mode: 0o600 });
    };
    const named = name => {
        if (typeof name !== 'string' || !BACKUP_NAME.test(name)) throw new Error('Not a backup file name.');
        return path.join(dir(), name);
    };
    const guard = fn => (e, ...args) => {
        if (!isTrusted(e)) throw new Error('Not allowed.');
        return fn(e, ...args);
    };

    async function cleanupEntry(id, f) {
        if (open.get(id) !== f) return;
        open.delete(id);
        f.closed = true;
        await f.chain.catch(() => {});
        try { await f.fh.close(); } catch (_) {}
        try { await fsp.unlink(f.tmp); } catch (_) {}
    }

    function cleanupOwner(sender) {
        const jobs = [];
        for (const [id, f] of open.entries()) {
            if (f.owner === sender) jobs.push(cleanupEntry(id, f));
        }
        return Promise.all(jobs);
    }

    function cleanupAll() {
        const jobs = [];
        for (const [id, f] of open.entries()) {
            jobs.push(cleanupEntry(id, f));
        }
        return Promise.all(jobs);
    }

    function watchSender(sender) {
        if (!sender || typeof sender !== 'object' || watchedSenders.has(sender)) return;
        watchedSenders.add(sender);
        if (typeof sender.once === 'function') {
            sender.once('destroyed', () => { cleanupOwner(sender); });
            sender.once('render-process-gone', () => { cleanupOwner(sender); });
        }
    }

    function register(ipcMain) {
        ipcMain.handle('backup:folder', guard(() => dir()));
        ipcMain.handle('backup:pick', guard(async () => {
            const res = await dialog.showOpenDialog({ properties: ['openDirectory', 'createDirectory'], defaultPath: dir() });
            if (res.canceled || !res.filePaths?.[0]) return null;
            save(res.filePaths[0]);
            return res.filePaths[0];
        }));
        ipcMain.handle('backup:open', guard((e, name) => {
            const final = named(name);
            return (async () => {
                await fsp.mkdir(path.dirname(final), { recursive: true, mode: 0o700 });
                const tmp = `${final}.part`;
                const fh = await fsp.open(tmp, 'w', 0o600);
                if (e?.sender?.isDestroyed?.()) {
                    await fh.close().catch(() => {});
                    await fsp.unlink(tmp).catch(() => {});
                    throw new Error('Renderer closed.');
                }
                const id = crypto.randomUUID();
                const entry = { fh, tmp, final, owner: e?.sender ?? null, chain: Promise.resolve(), closed: false };
                open.set(id, entry);
                watchSender(e?.sender);
                return id;
            })();
        }));
        ipcMain.handle('backup:chunk', guard((_e, id, part) => {
            const f = open.get(id);
            if (!f || f.closed) throw new Error('No such backup file open.');
            if (!(part instanceof Uint8Array) || part.length > MAX_CHUNK) throw new Error('Bad chunk.');
            const run = f.chain.then(async () => {
                if (open.get(id) !== f || f.closed) throw new Error('No such backup file open.');
                let offset = 0;
                while (offset < part.length) {
                    const { bytesWritten } = await f.fh.write(part, offset, part.length - offset);
                    if (bytesWritten <= 0) throw new Error('Short write.');
                    offset += bytesWritten;
                }
                return true;
            });
            f.chain = run.catch(() => {});
            return run;
        }));
        ipcMain.handle('backup:close', guard((_e, id) => {
            const f = open.get(id);
            if (!f || f.closed) throw new Error('No such backup file open.');
            f.closed = true;
            open.delete(id);
            return (async () => {
                await f.chain.catch(() => {});
                try {
                    await f.fh.sync();
                    await f.fh.close();
                    await fsp.rename(f.tmp, f.final);
                    return true;
                } catch (err) {
                    try { await f.fh.close(); } catch (_) {}
                    try { await fsp.unlink(f.tmp); } catch (_) {}
                    throw err;
                }
            })();
        }));
        ipcMain.handle('backup:abort', guard((_e, id) => {
            const f = open.get(id);
            if (!f) return false;
            return cleanupEntry(id, f).then(() => true);
        }));
        ipcMain.handle('backup:list', guard(() => (async () => {
            try { return (await fsp.readdir(dir())).filter(n => BACKUP_NAME.test(n)); } catch (_) { return []; }
        })()));
        ipcMain.handle('backup:remove', guard((_e, name) => {
            const final = named(name);
            return (async () => {
                await fsp.unlink(final);
                return true;
            })();
        }));
    }

    return { register, dir, cleanupAll };
}

module.exports = { createBackupFolder, BACKUP_NAME };
