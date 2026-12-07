// The desktop app's bridge for the page: the theme, the Bluetooth device
// chooser, the OS keychain for the rider's key and the pinned connection to
// the rider's phone.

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
});
