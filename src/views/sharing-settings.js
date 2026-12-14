// @ts-check
//
// <sharing-settings>: Settings, Sharing & privacy. What new rides suggest
// sharing and with whom, the route ends to hide, privacy zones, what waits
// to be sent, and (folded under Advanced) the servers shared rides go to.
// Training circles are with the challenges; the Share button is on a ride.
//
import { sharing, sharePosts } from '../daft-backend/index.js';
import { t, onLocaleChange } from '../i18n/index.js';
import { esc } from './training/format.js';
import { SUGGESTED_ENDPOINTS } from '../daft-protocol/share-endpoints.js';
import { sharesAvatar, setSharesAvatar } from './circle-avatar.js';

const AUDIENCES = /** @type {const} */ (['private', 'mutual', 'circle', 'public']);
import { GROUPS, CIRCLE_ONLY } from './share-switches.js';

class SharingSettings extends HTMLElement {
    connectedCallback() {
        this.abort = new AbortController();
        const signal = {signal: this.abort.signal};
        this._flash = '';
        this._serversOpen = false;
        this.addEventListener('click', e => this.onClick(e), signal);
        this.addEventListener('submit', e => this.onSubmit(e), signal);
        this.addEventListener('change', e => this.onChange(e), signal);
        this.addEventListener('toggle', e => {
            if(/** @type {Element} */ (e.target).matches?.('[data-sharing-servers]')) this._serversOpen = /** @type {HTMLDetailsElement} */ (e.target).open;
        }, {capture: true, ...signal});
        this._offLocale = onLocaleChange(() => this.render());
        this.render();
    }

    disconnectedCallback() {
        this.abort?.abort();
        this._offLocale?.();
        this._offLocale = null;
    }

    /** @param {string} text */
    say(text) {
        this._flash = text;
        this.render();
    }

    /** @param {Event} e */
    onChange(e) {
        const el = /** @type {HTMLInputElement} */ (e.target);
        if(el.name === 'circleAvatar') { setSharesAvatar(el.checked); return this.say(t(el.checked ? 'share.avatarOn' : 'share.avatarOff')); }
        const sw = el.getAttribute('data-share-switch');
        if(sw) {
            const [audience, cat] = sw.split(':');
            const s = sharePosts.getSettings();
            sharePosts.setSettings({...s, categories: {...s.categories, [audience]: {...s.categories[/** @type {'circle' | 'public'} */ (audience)], [cat]: el.checked}}});
            this.render();
            return;
        }
        if(el.name === 'defaultAudience') {
            sharePosts.setSettings({...sharePosts.getSettings(), defaultAudience: el.value, audienceChosen: true});
            this.render();
        }
    }

    /** @param {Event} e */
    async onClick(e) {
        const btn = /** @type {Element} */ (e.target).closest('[data-sharing-act]');
        if(!btn) return;
        if(btn.getAttribute('data-sharing-act') === 'suggest') return this.suggest();
        const act = btn.getAttribute('data-sharing-act');
        const arg = btn.getAttribute('data-arg') ?? '';
        if(act === 'remove-zone') {
            const s = sharePosts.getSettings();
            sharePosts.setSettings({...s, zones: s.zones.filter((_, i) => String(i) !== arg)});
            return this.render();
        }
        if(act === 'outbox-drop') {
            sharing.outbox.drop(arg);
            return this.render();
        }
        if(act === 'outbox-send') {
            try { await sharing.flush(); this._flash = ''; } catch(err) { this._flash = err instanceof Error ? err.message : String(err); }
            this.render();
        }
    }

    /** Adds the suggested servers to the fields, keeping the rider's own; saved only with Save. */
    suggest() {
        for(const name of /** @type {const} */ (['relays', 'blossom'])) {
            const field = /** @type {HTMLTextAreaElement | null} */ (this.querySelector(`[data-sharing-form="endpoints"] [name="${name}"]`));
            if(!field) continue;
            const have = field.value.split(/[\n,\s]+/).map(s => s.trim()).filter(Boolean);
            field.value = [...new Set([...have, ...SUGGESTED_ENDPOINTS[name]])].join('\n');
        }
        const note = this.querySelector('[data-suggest-note]');
        if(note) note.textContent = t('share.suggestedFilled');
    }

    /** @param {Event} e */
    onSubmit(e) {
        e.preventDefault();
        const form = /** @type {HTMLFormElement} */ (e.target);
        const kind = form.getAttribute('data-sharing-form');
        const fd = new FormData(form);
        if(kind === 'endpoints') {
            const lines = (/** @type {string} */ name) => String(fd.get(name) || '').split(/[\n,\s]+/).map(s => s.trim()).filter(Boolean);
            const {problems} = sharing.setEndpoints({relays: lines('relays'), blossom: lines('blossom'), onlyMyHosts: fd.get('onlyMyHosts') === 'on', peerRelays: fd.get('peerRelays') === 'on'});
            return this.say(problems.length
                ? t('rider.endpointsSkipped', {urls: problems.map(p => p.url).join(', ')})
                : t('rider.savedEndpoints'));
        }
        if(kind === 'trim') {
            sharePosts.setSettings({...sharePosts.getSettings(), trimM: Number(fd.get('trimM'))});
            return this.say(t('share.saved'));
        }
        if(kind === 'zone') {
            const s = sharePosts.getSettings();
            const zone = {lat: Number(fd.get('lat')), lon: Number(fd.get('lon')), radiusM: Number(fd.get('radiusM')) || 500};
            const next = sharePosts.setSettings({...s, zones: [...s.zones, zone]});
            return this.say(next.zones.length > s.zones.length ? t('share.zoneAdded') : t('share.zoneBad'));
        }
    }

    outboxHtml() {
        const waiting = sharing.outbox.list();
        if(!waiting.length) return '';
        return `
            <p class="rm--note" role="status">${esc(t('share.outbox', {n: waiting.length}))}
                <button type="button" class="btn rm--btn rm--quiet btn--quiet" data-sharing-act="outbox-send">${esc(t('share.sendNow'))}</button></p>
            <ul class="rm--list">${waiting.filter(w => w.lastError).map(w => `<li>${esc(w.lastError)}
                <button type="button" class="btn rm--btn rm--quiet btn--quiet" data-sharing-act="outbox-drop" data-arg="${esc(w.event.id)}">${esc(t('share.remove'))}</button></li>`).join('')}</ul>`;
    }

    render() {
        const s = sharePosts.getSettings();
        const ep = sharing.getEndpoints();
        const row = (/** @type {string} */ cat, /** @type {string} */ label) => `<tr><td>${esc(t(label))}</td>${['circle', 'public'].map(a => `
                        <td>${a === 'public' && CIRCLE_ONLY.has(cat) ? '' : `<input type="checkbox" data-share-switch="${a}:${cat}" aria-label="${esc(t(label))}, ${esc(t(`share.audience.${a}`))}" ${s.categories[/** @type {'circle' | 'public'} */ (a)][/** @type {import('../daft-protocol/share-privacy.js').ShareCategory} */ (cat)] ? 'checked' : ''}>`}</td>`).join('')}</tr>`;
        this.innerHTML = `
            ${this._flash ? `<p class="rm--note" role="status"><b>${esc(this._flash)}</b></p>` : ''}
            ${this.outboxHtml()}
            <p class="rm--note">${esc(t('share.whatNote'))}</p>
            <fieldset class="rm--choices">
                <legend>${esc(t('share.defaultAudience'))}</legend>
                ${AUDIENCES.map(a => `<label class="rm--check"><input type="radio" name="defaultAudience" value="${a}" ${s.defaultAudience === a ? 'checked' : ''}> <span>${esc(t(`share.audience.${a}`))}</span></label>`).join('')}
            </fieldset>
            <table class="rm--table">
                <thead><tr><th></th><th>${esc(t('share.audience.circle'))}</th><th>${esc(t('share.audience.public'))}</th></tr></thead>
                <tbody>
                    <tr><td>${esc(t('share.catSummary'))}</td><td><input type="checkbox" checked disabled aria-label="${esc(t('share.catSummary'))}, ${esc(t('share.audience.circle'))}"></td><td><input type="checkbox" checked disabled aria-label="${esc(t('share.catSummary'))}, ${esc(t('share.audience.public'))}"></td></tr>
                    ${row('file', 'share.catFile')}
                    ${GROUPS.map(g => `<tr class="rm--group"><th colspan="3" scope="rowgroup">${esc(t(g.label))}</th></tr>${g.cats.map(([cat, label]) => row(cat, label)).join('')}`).join('')}
                </tbody>
            </table>
            <label class="rm--check"><input type="checkbox" name="circleAvatar" ${sharesAvatar() ? 'checked' : ''}> <span>${esc(t('share.avatar'))}<small class="rm--note">${esc(t('share.avatarHint'))}</small></span></label>
            <form class="rm--form rm--inline" data-sharing-form="trim">
                <label class="field">${esc(t('share.trimLabel'))}
                    <input class="input" name="trimM" type="number" min="0" max="2000" step="50" value="${s.trimM}">
                </label>
                <button type="submit" class="btn rm--btn">${esc(t('share.save'))}</button>
            </form>
            <p class="rm--note">${esc(t('share.zonesNote'))}</p>
            <ul class="rm--list">
                ${s.zones.map((z, i) => `<li>${z.lat.toFixed(4)}, ${z.lon.toFixed(4)} · ${z.radiusM} m
                    <button type="button" class="btn rm--btn rm--quiet btn--quiet" data-sharing-act="remove-zone" data-arg="${i}">${esc(t('share.remove'))}</button></li>`).join('')}
            </ul>
            <form class="rm--form rm--inline" data-sharing-form="zone">
                <input class="input" name="lat" type="number" step="any" min="-90" max="90" placeholder="${esc(t('share.lat'))}" aria-label="${esc(t('share.lat'))}" required>
                <input class="input" name="lon" type="number" step="any" min="-180" max="180" placeholder="${esc(t('share.lon'))}" aria-label="${esc(t('share.lon'))}" required>
                <input class="input" name="radiusM" type="number" min="100" max="5000" step="50" value="500" aria-label="${esc(t('share.radius'))}">
                <button type="submit" class="btn rm--btn">${esc(t('share.addZone'))}</button>
            </form>
            <details class="settings__advanced" data-sharing-servers ${this._serversOpen ? 'open' : ''}>
                <summary class="settings__advanced-summary">${esc(t('settings.advanced'))}: ${esc(t('rider.relaysBlossom'))}</summary>
                <p class="rm--note">${esc(t('share.serversLead'))}</p>
                <form class="rm--form" data-sharing-form="endpoints">
                    <label class="field"><span data-term="servers">${esc(t('rider.nostrRelaysLabel'))}</span>
                        <textarea class="input" name="relays" rows="2">${esc(ep.relays.join('\n'))}</textarea>
                    </label>
                    <label class="field">${esc(t('rider.blossomServersLabel'))}
                        <textarea class="input" name="blossom" rows="2">${esc(ep.blossom.join('\n'))}</textarea>
                    </label>
                    <label class="rm--check">
                        <input type="checkbox" name="onlyMyHosts" ${ep.onlyMyHosts ? 'checked' : ''}>
                        <span>${esc(t('rider.onlyMyHosts'))}</span>
                    </label>
                    <label class="rm--check">
                        <input type="checkbox" name="peerRelays" ${ep.peerRelays ? 'checked' : ''}>
                        <span>${esc(t('rider.peerRelays'))}</span>
                    </label>
                    <div class="rm--buttons">
                        <button type="button" class="btn rm--btn btn--secondary" data-sharing-act="suggest">${esc(t('share.suggestServers'))}</button>
                        <button type="submit" class="btn rm--btn">${esc(t('rider.saveEndpoints'))}</button>
                    </div>
                    <p class="rm--note" data-suggest-note role="status"></p>
                </form>
            </details>`;
    }
}

if(!customElements.get('sharing-settings')) customElements.define('sharing-settings', SharingSettings);

export { SharingSettings };
