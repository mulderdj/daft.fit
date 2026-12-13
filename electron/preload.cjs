// The desktop app's bridge for the page: the theme, the Bluetooth device
// chooser, the OS keychain for the rider's key, the pinned connection to the
// rider's phone and access for AI apps.

const { contextBridge, ipcRenderer } = require('electron');

contextBridge.exposeInMainWorld('daftDesktop', {
    setTheme: info => ipcRenderer.invoke('theme:set', info),
    onBluetoothDevices: fn => {
        const listener = (_e, data) => fn(data);
        ipcRenderer.on('bt:devices', listener);
        return () => ipcRenderer.removeListener('bt:devices', listener);
    },
    pickBluetooth: deviceId => ipcRenderer.invoke('bt:pick', deviceId),
    cancelBluetooth: () => ipcRenderer.invoke('bt:cancel'),
    // the rider's key, sealed by the OS keychain through safeStorage (src/storage/key-vault.js)
    keyVault: {
        available: () => ipcRenderer.invoke('keyvault:available'),
        seal: text => ipcRenderer.invoke('keyvault:seal', text),
        open: data => ipcRenderer.invoke('keyvault:open', data),
    },
    // Garmin and intervals.icu, fetched by the main process (electron/connector-http.cjs)
    connectorFetch: req => ipcRenderer.invoke('connectors:fetch', req),
    // the backup folder (electron/backup-folder.cjs): file names only, never paths
    backup: {
        folder: () => ipcRenderer.invoke('backup:folder'),
        pick: () => ipcRenderer.invoke('backup:pick'),
        open: name => ipcRenderer.invoke('backup:open', name),
        chunk: (id, part) => ipcRenderer.invoke('backup:chunk', id, part),
        close: id => ipcRenderer.invoke('backup:close', id),
        abort: id => ipcRenderer.invoke('backup:abort', id),
        list: () => ipcRenderer.invoke('backup:list'),
        remove: name => ipcRenderer.invoke('backup:remove', name),
    },
    // access for AI apps (electron/ai-bridge.cjs): the rider's keys, and the
    // calls the main process has checked and wants answered (src/coach/bridge.js)
    aiAccess: {
        list: rider => ipcRenderer.invoke('ai:list', rider),
        create: grant => ipcRenderer.invoke('ai:create', grant),
        revoke: (id, rider) => ipcRenderer.invoke('ai:revoke', id, rider),
        riders: ids => ipcRenderer.invoke('ai:riders', ids),
        answer: fn => {
            ipcRenderer.on('ai:call', async (_e, {id, ...call}) => {
                let got;
                try { got = await fn(call); } catch(_) { got = {code: 'failed'}; }
                ipcRenderer.invoke('ai:reply', id, got).catch(() => ipcRenderer.invoke('ai:reply', id, {code: 'failed'}));
            });
            return ipcRenderer.invoke('ai:ready');
        },
    },
    // phone pairing (electron/pairing-transport.cjs): a pin in, a connection id
    // out; frames as text; daftfit://pair links the OS hands the app
    pairing: {
        connect: pin => ipcRenderer.invoke('pairing:connect', pin),
        send: (id, text) => ipcRenderer.invoke('pairing:send', id, text),
        close: id => ipcRenderer.invoke('pairing:close', id),
        onEvent: fn => {
            const listener = (_e, ev) => fn(ev);
            ipcRenderer.on('pairing:event', listener);
            return () => ipcRenderer.removeListener('pairing:event', listener);
        },
        takeLink: () => ipcRenderer.invoke('pairing:takeLink'),
        onLink: fn => {
            const listener = (_e, uri) => fn(uri);
            ipcRenderer.on('pairing:link', listener);
            return () => ipcRenderer.removeListener('pairing:link', listener);
        },
    },
    onPowerState: fn => {
        const listener = (_e, state) => fn(state);
        ipcRenderer.on('desktop:power-state', listener);
        return () => ipcRenderer.removeListener('desktop:power-state', listener);
    },
});
