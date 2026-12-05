// The hidden window that holds one pinned WebSocket to the rider's phone
// (pairing-transport.cjs). Main says where to connect; this only relays text.

const { ipcRenderer } = require('electron');

ipcRenderer.invoke('pairsock:url').then(url => {
    if(typeof url !== 'string') return;
    let opened = false;
    let ws;
    try {
        ws = new WebSocket(url);
    } catch(_) {
        ipcRenderer.send('pairsock:closed', {opened});
        return;
    }
    ws.onopen = () => { opened = true; ipcRenderer.send('pairsock:open'); };
    ws.onmessage = e => { if(typeof e.data === 'string') ipcRenderer.send('pairsock:message', e.data); };
    ws.onclose = () => ipcRenderer.send('pairsock:closed', {opened});
    ipcRenderer.on('pairsock:send', (_e, text) => { if(ws.readyState === 1) ws.send(String(text)); });
    ipcRenderer.on('pairsock:close', () => { try { ws.close(1000); } catch(_) {} });
});
