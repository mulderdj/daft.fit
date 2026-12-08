//
// <sensor-panel>: the small panel under a sensor button in the Ride header.
// Status, the device, its battery when it reports one, Connect / Disconnect,
// and for the trainer its mode (ERG, Resistance, Slope), the mode lock and
// the target. "All sensors" opens Settings.
//
// A <connection-switch data-panel> or a <sensor-tray> button asks for it with
// 'ui:sensor-panel' {for, anchor}; "+N" asks with {for: 'more', ids}: a list
// of those sensors, each opening its own panel. "Log" shows the sensor's
// connection log (src/ble/ble-log.js) with packet recording for test fixtures;
// "Packets" shows the last raw packets in its place, received (<) and sent (>).
// The trainer's mode control is markup inside the element
// ([data-sp-trainer]); it is moved into the panel, so it keeps working as is.
//

import './sensor-panel.css';
import { xf } from '../functions.js';
import { sensors } from '../sensors.js';
import { esc } from './training/format.js';
import { t } from '../i18n/index.js';
import { SENSORS, icon } from './sensor-icons.js';
import { bleLog } from '../ble/ble-log.js';
import { uuidToName } from '../ble/uuids.js';
import { fileHandler } from '../file.js';

const LOG_SHOWN = 30;
const PACKETS_EVERY_MS = 500;

function clock(t) {
    const d = new Date(t);
    return [d.getHours(), d.getMinutes(), d.getSeconds()].map(n => String(n).padStart(2, '0')).join(':');
}

function saveJson(data, name) {
    fileHandler.save(JSON.stringify(data, null, 1), name, 'application/json');
}

function stamp() {
    return new Date().toISOString().slice(0, 16).replace(/[-:]/g, '').replace('T', '-');
}

const nameOf = id => SENSORS[id]?.name;
const statusText = status => t(['on', 'loading'].includes(status) ? `sensor.${status}` : 'sensor.off');

class SensorPanel extends HTMLElement {
    connectedCallback() {
        if(!this.$dialog) {
            this.state = {};
            for(const id of Object.keys(SENSORS)) this.state[id] = {status: 'off', name: null, battery: null};
            this.$trainer = this.querySelector('[data-sp-trainer]');
            this.$trainer?.remove();
            this.innerHTML = `<dialog class="sensor-panel" aria-label="${esc(t('sensor.panel'))}" data-i18n-aria="sensor.panel"></dialog>`;
            this.$dialog = this.querySelector('dialog');
            // the trainer's controls go back into the page at once (inside the closed
            // panel), so they keep following the mode and target while it is closed
            this.frame();
        }
        this.abort?.abort();
        this.abort = new AbortController();
        const signal = {signal: this.abort.signal};
        this.$dialog.addEventListener('click', e => this.onClick(e), signal);
        this.$dialog.addEventListener('keydown', e => { if(e.key === 'Escape') this.close(); }, signal);
        for(const id of Object.keys(SENSORS)) {
            xf.sub(`${id}:connected`,    () => this.set(id, {status: 'on'}), signal);
            xf.sub(`${id}:connecting`,   () => this.set(id, {status: 'loading'}), signal);
            xf.sub(`${id}:disconnected`, () => this.set(id, {status: 'off', battery: null}), signal);
            xf.sub(`${id}:name`,         name => this.set(id, {name}), signal);
            xf.sub(`${id}:batteryLevel`, level => this.set(id, {battery: level}), signal);
        }
        xf.sub('ui:sensor-panel', ({for: id, anchor, ids} = {}) => { if(ids) this.moreIds = ids; this.open(id, anchor); }, signal);
        xf.sub('ble:log', entry => { if(this.showLog && this.$dialog.open && entry.id === this.for) this.renderLog(); }, signal);
        xf.sub('ble:recording', () => { if(this.showLog && this.$dialog.open) this.renderLog(); }, signal);
    }

    disconnectedCallback() {
        this.abort?.abort();
        clearTimeout(this.packetTimer);
    }

    set(id, change) {
        Object.assign(this.state[id], change);
        if(this.$dialog.open && this.for === id) this.render();
    }

    open(id, anchor) {
        if(!nameOf(id) && id !== 'more') return;
        if(this.$dialog.open && this.for === id) return this.close();
        this.for = id;
        this.render();
        if(typeof this.$dialog.showModal === 'function') { if(!this.$dialog.open) this.$dialog.showModal(); }
        else this.$dialog.setAttribute('open', '');
        this.place(anchor);
    }

    close() {
        if(typeof this.$dialog.close === 'function') this.$dialog.close();
        this.$dialog.removeAttribute('open');
    }

    // just under the button, inside the window
    place(anchor) {
        const r = anchor?.getBoundingClientRect?.();
        if(!r) return;
        this.lastAnchor = anchor;
        const vw = window.innerWidth || 0;
        const vh = window.innerHeight || 0;
        const width = this.$dialog.offsetWidth || 300;
        const left = Math.max(8, Math.min(r.left, vw - width - 8));
        const rawTop = r.bottom + 8;
        const top = vh > 0 ? Math.max(8, Math.min(rawTop, Math.max(8, vh - 120))) : rawTop;
        this.$dialog.style.left = `${left}px`;
        this.$dialog.style.top = `${top}px`;
        this.$dialog.style.setProperty('--sp-top', `${top}px`);
    }

    onClick(e) {
        if(e.target === this.$dialog) {                          // the backdrop, not the panel's own padding
            const r = this.$dialog.getBoundingClientRect();
            const inside = e.clientX >= r.left && e.clientX <= r.right && e.clientY >= r.top && e.clientY <= r.bottom;
            if(!inside) this.close();
            return;
        }
        const pick = e.target.closest('[data-sp-open]');
        if(pick) { this.for = pick.dataset.spOpen; this.render(); return; }
        const b = e.target.closest('[data-sp]');
        if(!b) return;
        if(b.dataset.sp === 'switch') xf.dispatch(`ui:${this.for}:switch`);
        if(b.dataset.sp === 'close') this.close();
        if(b.dataset.sp === 'log') { this.showLog = !this.showLog; this.render(); }
        if(b.dataset.sp === 'packets') { this.showPackets = !this.showPackets; this.renderLog(); }
        if(b.dataset.sp === 'record') {
            if(bleLog.isRecording()) saveJson(bleLog.stopRecording(), `daft-ble-${stamp()}.json`);
            else bleLog.startRecording();
            this.renderLog();
        }
        if(b.dataset.sp === 'save-log') saveJson({log: bleLog.list(), packets: bleLog.recent()}, `daft-ble-log-${stamp()}.json`);
        if(b.dataset.sp === 'all') {
            // Settings > Devices & sync is where sensors are paired
            this.close();
            xf.dispatch('ui:page-set', 'settings');
            try { history.replaceState({page: 'settings'}, '', '#settings/devices'); } catch(_) {}
            window.dispatchEvent(new CustomEvent('settings:section', {detail: 'devices'}));
        }
    }

    // the frame is made once; the trainer's mode control stays in it (its
    // buttons keep their listeners and state), only the text changes
    frame() {
        if(this.$rows) return;
        this.$dialog.innerHTML = `
            <div class="sp-head cluster">
                <h2 class="sp-title" data-k="title"></h2>
                <span class="sp-status" data-k="status"></span>
                <button type="button" class="btn btn--icon sp-close" data-sp="close" aria-label="${esc(t('common.close'))}" data-i18n-aria="common.close">×</button>
            </div>
            <dl class="sp-rows" data-k="rows"></dl>
            <ul class="sp-list" data-k="list"></ul>
            <div class="sp-trainer" data-k="trainer"></div>
            <div class="sp-log" data-k="log" hidden>
                <ol class="sp-log__list" data-k="log-list" aria-label="${esc(t('ride.connectionLog'))}" data-i18n-aria="ride.connectionLog"></ol>
                <div class="sp-log__actions">
                    <button type="button" class="btn btn--quiet" data-sp="packets" aria-pressed="false" data-i18n="ride.packets">${esc(t('ride.packets'))}</button>
                    <button type="button" class="btn btn--quiet" data-sp="record"></button>
                    <button type="button" class="btn btn--quiet" data-sp="save-log" data-i18n="ride.saveLog">${esc(t('ride.saveLog'))}</button>
                </div>
            </div>
            <div class="sp-actions cluster cluster--wrap">
                <button type="button" class="btn" data-sp="switch"></button>
                <button type="button" class="btn btn--quiet" data-sp="log" aria-pressed="false" data-i18n="ride.log">${esc(t('ride.log'))}</button>
                <button type="button" class="btn btn--quiet" data-sp="all" data-i18n="ride.allSensors">${esc(t('ride.allSensors'))}</button>
            </div>`;
        const k = name => this.$dialog.querySelector(`[data-k="${name}"]`);
        this.$title = k('title'); this.$status = k('status'); this.$rows = k('rows'); this.$slot = k('trainer'); this.$list = k('list');
        this.$switch = this.$dialog.querySelector('[data-sp="switch"]');
        this.$log = k('log'); this.$logList = k('log-list');
        this.$logButton = this.$dialog.querySelector('[data-sp="log"]');
        this.$record = this.$dialog.querySelector('[data-sp="record"]');
        this.$packets = this.$dialog.querySelector('[data-sp="packets"]');
        if(this.$trainer) this.$slot.append(this.$trainer);
    }

    render() {
        this.frame();
        if(this.for === 'more') return this.renderList();
        this.$list.hidden = true;
        this.$switch.hidden = false;
        const id = this.for, s = this.state[id];
        const saved = sensors.list().find(d => d.identifier === id);
        const device = s.name ?? saved?.name ?? null;
        const connected = s.status === 'on';
        this.$title.textContent = nameOf(id);
        this.$status.textContent = statusText(s.status);
        this.$status.dataset.status = s.status;
        this.$rows.innerHTML = `
            ${device ? `<div><dt>${esc(t(connected ? 'sensor.device' : 'sensor.lastUsed'))}</dt><dd data-k="device">${esc(device)}</dd></div>` : ''}
            ${connected && Number.isFinite(s.battery) ? `<div><dt>${esc(t('sensor.battery'))}</dt><dd data-k="battery">${Math.round(s.battery)} %</dd></div>` : ''}`;
        this.$rows.hidden = !this.$rows.querySelector('div');
        this.$slot.hidden = id !== 'ble:controllable' || !this.$trainer;
        this.$switch.textContent = t(connected ? 'sensor.disconnect' : s.status === 'loading' ? 'common.cancel' : 'sensor.connect');
        this.$switch.className = `btn ${connected ? 'btn--secondary' : 'btn--primary'}`;
        this.$logButton.hidden = false;
        this.$logButton.setAttribute('aria-pressed', String(!!this.showLog));
        this.$log.hidden = !this.showLog;
        if(this.showLog) this.renderLog();
    }

    // newest first; the recorder keeps every sensor's packets, saved as one file
    renderLog() {
        const entries = (this.showPackets ? bleLog.recent(this.for) : bleLog.list(this.for)).slice(-LOG_SHOWN).reverse();
        const row = this.showPackets
            ? p => `<li class="sp-log__entry"><time>${clock(p.t)}</time> ${p.dir === 'out' ? '&gt;' : '&lt;'} ${esc(uuidToName(p.char))} <code>${esc(p.hex)}</code></li>`
            : e => `<li class="sp-log__entry" data-kind="${esc(e.kind)}"><time>${clock(e.t)}</time> ${esc(e.text)}</li>`;
        this.$logList.innerHTML = entries.length ? entries.map(row).join('') : `<li class="sp-log__empty">${esc(t('sensor.logEmpty'))}</li>`;
        this.$packets.setAttribute('aria-pressed', String(!!this.showPackets));
        // packets come several times a second and aren't announced: look again while they show
        clearTimeout(this.packetTimer);
        if(this.showPackets) this.packetTimer = setTimeout(() => {
            if(this.showLog && this.$dialog.open && this.for !== 'more') this.renderLog();
        }, PACKETS_EVERY_MS);
        const recording = bleLog.isRecording();
        this.$record.textContent = t(recording ? 'sensor.stopRecording' : 'sensor.record', {n: bleLog.packetCount()});
        this.$record.setAttribute('aria-pressed', String(recording));
    }

    // "+N": the sensors that didn't fit in the header
    renderList() {
        const ids = (this.moreIds ?? []).filter(id => nameOf(id));
        this.$title.textContent = t('settings.sensors');
        this.$status.textContent = '';
        this.$rows.hidden = true;
        this.$slot.hidden = true;
        this.$switch.hidden = true;
        this.$logButton.hidden = true;
        this.$log.hidden = true;
        this.$list.hidden = false;
        this.$list.innerHTML = ids.map(id => `
            <li><button type="button" class="sp-pick" data-sp-open="${id}">${icon(id, 'sp-pick__icon')}
                <span class="sp-pick__name">${esc(nameOf(id))}</span>
                <span class="sp-status" data-status="${this.state[id].status}">${esc(statusText(this.state[id].status))}</span></button></li>`).join('');
    }
}

customElements.define('sensor-panel', SensorPanel);

export { SensorPanel };
