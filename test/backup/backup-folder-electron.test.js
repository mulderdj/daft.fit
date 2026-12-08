/**
 * @jest-environment node
 */
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { createBackupFolder } = require('../../electron/backup-folder.cjs');

const NAME = 'daft-ana-abcdef01-2026-12-08-120000.daftbackup';

function setup({trusted = true, picked = null} = {}) {
    const root = fs.mkdtempSync(path.join(os.tmpdir(), 'daft-backup-'));
    const handlers = {};
    const ipcMain = {handle: (ch, fn) => { handlers[ch] = fn; }};
    const dialog = {showOpenDialog: async () => picked ? {canceled: false, filePaths: [picked]} : {canceled: true, filePaths: []}};
    createBackupFolder({
        app: {getPath: () => root}, dialog, isTrusted: () => trusted,
        configFile: path.join(root, 'cfg.json'), defaultDir: path.join(root, 'Backups'),
    }).register(ipcMain);
    const call = (ch, ...args) => handlers[ch]({}, ...args);
    return {root, call};
}

describe('electron backup folder', () => {
    test('writes in chunks to .part, renames on close, 0600, lists and removes', async () => {
        const {root, call} = setup();
        expect(await call('backup:folder')).toBe(path.join(root, 'Backups'));
        const id = await call('backup:open', NAME);
        await call('backup:chunk', id, new Uint8Array([1, 2]));
        expect(fs.existsSync(path.join(root, 'Backups', `${NAME}.part`))).toBe(true);
        expect(await call('backup:list')).toEqual([]);
        await call('backup:chunk', id, new Uint8Array([3]));
        await call('backup:close', id);
        const file = path.join(root, 'Backups', NAME);
        expect([...fs.readFileSync(file)]).toEqual([1, 2, 3]);
        if(process.platform !== 'win32') expect(fs.statSync(file).mode & 0o777).toBe(0o600);
        fs.writeFileSync(path.join(root, 'Backups', 'notes.txt'), 'x');
        expect(await call('backup:list')).toEqual([NAME]);
        await call('backup:remove', NAME);
        expect(fs.existsSync(file)).toBe(false);
    });

    test('abort deletes the .part; names and paths are refused; untrusted pages refused', async () => {
        const {root, call} = setup();
        const id = await call('backup:open', NAME);
        await call('backup:abort', id);
        expect(fs.readdirSync(path.join(root, 'Backups'))).toEqual([]);
        expect(() => call('backup:open', '../../evil.daftbackup')).toThrow(/Not a backup file name/);
        expect(() => call('backup:remove', 'notes.txt')).toThrow(/Not a backup file name/);
        const other = setup({trusted: false});
        expect(() => other.call('backup:list')).toThrow(/Not allowed/);
    });

    test('a picked folder is remembered', async () => {
        const dest = fs.mkdtempSync(path.join(os.tmpdir(), 'daft-picked-'));
        const {call} = setup({picked: dest});
        expect(await call('backup:pick')).toBe(dest);
        expect(await call('backup:folder')).toBe(dest);
    });
});
