// The desktop app's bridge for the page (src/platform/server.js): read and
// change the account server the app talks to (Settings > Server).

const { contextBridge, ipcRenderer } = require('electron');

contextBridge.exposeInMainWorld('soigneurDesktop', {
    server: () => ipcRenderer.invoke('server:get'),
    setServer: origin => ipcRenderer.invoke('server:set', origin),
    trustRoot: fingerprint => ipcRenderer.invoke('server:trust-root', fingerprint),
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
});
