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
const path = require('node:path');
const crypto = require('node:crypto');

const BACKUP_NAME = /^daft-[a-z0-9-]+-[0-9a-f]{8}-\d{4}-\d{2}-\d{2}-\d{6}(-before-restore)?\.daftbackup$/;
const MAX_CHUNK = 8 * 1024 * 1024;

function createBackupFolder({ app, dialog, isTrusted, configFile, defaultDir }) {
    const config = configFile ?? path.join(app.getPath('userData'), 'backup-folder.json');
    const fallback = defaultDir ?? path.join(app.getPath('documents'), 'DAFT.fit Backups');
    const open = new Map();   // id -> {fd, tmp, final}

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
        return fn(...args);
    };

    function register(ipcMain) {
        ipcMain.handle('backup:folder', guard(() => dir()));
        ipcMain.handle('backup:pick', guard(async () => {
            const res = await dialog.showOpenDialog({ properties: ['openDirectory', 'createDirectory'], defaultPath: dir() });
            if (res.canceled || !res.filePaths?.[0]) return null;
            save(res.filePaths[0]);
            return res.filePaths[0];
        }));
        ipcMain.handle('backup:open', guard(name => {
            const final = named(name);
            fs.mkdirSync(path.dirname(final), { recursive: true, mode: 0o700 });
            const tmp = `${final}.part`;
            const fd = fs.openSync(tmp, 'w', 0o600);
            const id = crypto.randomUUID();
            open.set(id, { fd, tmp, final });
            return id;
        }));
        ipcMain.handle('backup:chunk', guard((id, part) => {
            const f = open.get(id);
            if (!f) throw new Error('No such backup file open.');
            if (!(part instanceof Uint8Array) || part.length > MAX_CHUNK) throw new Error('Bad chunk.');
            fs.writeSync(f.fd, part);
            return true;
        }));
        ipcMain.handle('backup:close', guard(id => {
            const f = open.get(id);
            if (!f) throw new Error('No such backup file open.');
            open.delete(id);
            fs.fsyncSync(f.fd);
            fs.closeSync(f.fd);
            fs.renameSync(f.tmp, f.final);
            return true;
        }));
        ipcMain.handle('backup:abort', guard(id => {
            const f = open.get(id);
            if (!f) return false;
            open.delete(id);
            try { fs.closeSync(f.fd); } catch (_) {}
            try { fs.unlinkSync(f.tmp); } catch (_) {}
            return true;
        }));
        ipcMain.handle('backup:list', guard(() => {
            try { return fs.readdirSync(dir()).filter(n => BACKUP_NAME.test(n)); } catch (_) { return []; }
        }));
        ipcMain.handle('backup:remove', guard(name => {
            fs.unlinkSync(named(name));
            return true;
        }));
    }

    return { register, dir };
}

module.exports = { createBackupFolder, BACKUP_NAME };
