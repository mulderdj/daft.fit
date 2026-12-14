// @ts-check
//
// <connectors-settings>: Settings > Connectors (Garmin Personal API & intervals.icu).
// Light-DOM custom element using @daft/ui tokens, zero emoticons, and strict
// secret hygiene (inputs are cleared immediately once sealed in the vault).
//

import { xf } from '../functions.js';
import { connectors as defaultConnectors } from '../connectors/index.js';
import { t, onLocaleChange } from '../i18n/index.js';
import { platform as defaultPlatform } from '../platform/index.js';

/** @param {unknown} v */
function esc(v) {
    return String(v ?? '')
        .replace(/&/g, '&amp;')
        .replace(/</g, '&lt;')
        .replace(/>/g, '&gt;')
        .replace(/"/g, '&quot;');
}

/** @param {number | null | undefined} ts */
function fmtSyncTime(ts) {
    if (typeof ts !== 'number' || !Number.isFinite(ts) || ts <= 0) return null;
    try {
        return new Date(ts).toISOString().replace('T', ' ').slice(0, 16) + ' UTC';
    } catch {
        return null;
    }
}

/**
 * @param {'disconnected' | 'active' | 'expiring-soon' | 'revoked' | 'rate-limited'} state
 */
function statusLabel(state) {
    switch (state) {
        case 'active': return t('connectors.statusActive');
        case 'expiring-soon': return t('connectors.statusExpiringSoon');
        case 'revoked': return t('connectors.statusRevoked');
        case 'rate-limited': return t('connectors.statusRateLimited');
        default: return t('connectors.statusDisconnected');
    }
}

class ConnectorsSettings extends HTMLElement {
    /** @type {typeof defaultConnectors} */
    static controller = defaultConnectors;

    constructor() {
        super();
        /** @type {typeof defaultConnectors | null} */
        this._controller = null;
        this._platform = null;
        /** @type {'garmin' | 'intervals' | null} */
        this._busy = null;
        /** @type {{ garmin?: string | null, intervals?: string | null }} */
        this._feedback = {};
        /** @type {AbortController | null} */
        this._abort = null;
        /** @type {(() => void) | null} */
        this._unsubLocale = null;
    }

    get controller() {
        return this._controller ?? ConnectorsSettings.controller;
    }

    set controller(next) {
        this._controller = next;
        if (this.isConnected) this.render();
    }

    connectedCallback() {
        this._abort = new AbortController();
        const signal = { signal: this._abort.signal };
        xf.sub('connectors:status', () => this.render(), signal);
        if (typeof window !== 'undefined') {
            window.addEventListener('riders:changed', () => this.render(), signal);
        }
        this._unsubLocale = onLocaleChange(() => this.render());
        this.addEventListener('click', (e) => this._onClick(e), signal);
        this.addEventListener('submit', (e) => this._onSubmit(e), signal);
        this.render();
    }

    disconnectedCallback() {
        this._abort?.abort();
        this._abort = null;
        if (this._unsubLocale) {
            this._unsubLocale();
            this._unsubLocale = null;
        }
    }

    /** @param {SubmitEvent} e */
    async _onSubmit(e) {
        const form = /** @type {HTMLFormElement | null} */ (
            e.target instanceof HTMLElement ? e.target.closest('form[data-connector-form]') : null
        );
        if (!form) return;
        e.preventDefault();
        const service = form.getAttribute('data-connector-form');
        if (service === 'garmin') {
            const keyInput = /** @type {HTMLInputElement | null} */ (form.querySelector('[data-garmin-key]'));
            const expInput = /** @type {HTMLInputElement | null} */ (form.querySelector('[data-garmin-expiry]'));
            const apiKey = keyInput?.value.trim() ?? '';
            const expiresOn = expInput?.value.trim() || null;
            if (keyInput) keyInput.value = '';
            await this._runAction('garmin', async () => {
                await this.controller.connectGarmin({ apiKey, expiresOn });
                this._feedback.garmin = null;
            });
        } else if (service === 'intervals') {
            const keyInput = /** @type {HTMLInputElement | null} */ (form.querySelector('[data-intervals-key]'));
            const athInput = /** @type {HTMLInputElement | null} */ (form.querySelector('[data-intervals-athlete]'));
            const apiKey = keyInput?.value.trim() ?? '';
            const athleteId = athInput?.value.trim() || '0';
            if (keyInput) keyInput.value = '';
            await this._runAction('intervals', async () => {
                await this.controller.connectIntervals({ apiKey, athleteId });
                this._feedback.intervals = null;
            });
        }
    }

    /** @param {MouseEvent} e */
    async _onClick(e) {
        const btn = /** @type {HTMLButtonElement | null} */ (
            e.target instanceof HTMLElement ? e.target.closest('button[data-connector-action]') : null
        );
        if (!btn || btn.disabled) return;
        const action = btn.getAttribute('data-connector-action');
        if (action === 'garmin-sync') {
            await this._runAction('garmin', async () => {
                const res = await this.controller.syncGarmin({ manual: true });
                this._feedback.garmin = res?.error ?? null;
            });
        } else if (action === 'garmin-history') {
            const range = /** @type {HTMLSelectElement | null} */ (this.querySelector('[data-garmin-history-range]'))?.value ?? '1y';
            await this._runAction('garmin', async () => {
                const res = await this.controller.setGarminHistory(/** @type {any} */ (range));
                this._feedback.garmin = res?.error ?? null;
            });
        } else if (action === 'garmin-disconnect') {
            this.controller.disconnectGarmin();
            this._feedback.garmin = null;
            this.render();
        } else if (action === 'intervals-sync') {
            await this._runAction('intervals', async () => {
                const res = await this.controller.syncIntervals({ manual: true });
                this._feedback.intervals = res?.error ?? null;
            });
        } else if (action === 'intervals-disconnect') {
            this.controller.disconnectIntervals();
            this._feedback.intervals = null;
            this.render();
        }
    }

    /**
     * @param {'garmin' | 'intervals'} service
     * @param {() => Promise<void>} fn
     */
    async _runAction(service, fn) {
        if (this._busy) return;
        this._busy = service;
        this.render();
        try {
            await fn();
        } catch (err) {
            this._feedback[service] = err instanceof Error ? err.message : String(err);
        } finally {
            this._busy = null;
            this.render();
        }
    }

    /** Older Garmin history: how far back, and how far it got. @param {boolean} busy */
    _historyHtml(busy) {
        const h = this.controller.garminHistory();
        const ranges = ['3m', '6m', '1y', '2y', 'all'];
        const chosen = h.range ?? '1y';
        const progress = h.from
            ? (h.done ? t('connectors.historyDone', { health: h.healthOldest, activities: h.activitiesOldest })
                : t('connectors.historyBusy', { health: h.healthOldest, from: h.from }))
            : t('connectors.historyNow', { health: h.healthOldest, activities: h.activitiesOldest });
        return `<div class="connector-card__history" data-garmin-history>
            <p class="connector-card__meta">${esc(t('connectors.historyHint'))}</p>
            <div class="connector-card__actions">
                <select class="input" data-garmin-history-range aria-label="${esc(t('connectors.historyLabel'))}">
                    ${ranges.map((r) => `<option value="${r}"${r === chosen ? ' selected' : ''}>${esc(t(`connectors.history.${r}`))}</option>`).join('')}
                </select>
                <button type="button" class="btn btn--secondary" data-connector-action="garmin-history" ${busy ? 'disabled' : ''}>${esc(t('connectors.historyGet'))}</button>
            </div>
            <p class="connector-card__meta" role="status">${esc(progress)}</p>
        </div>`;
    }

    render() {
        const snap = this.controller.getStatus();
        const g = snap.garmin;
        const icu = snap.intervals;
        const garminBusy = this._busy === 'garmin';
        const icuBusy = this._busy === 'intervals';

        const gSyncTime = fmtSyncTime(g.lastSyncAt);
        const gMetaParts = [];
        if (g.expiresOn) {
            gMetaParts.push(
                g.daysRemaining !== null && g.daysRemaining <= 7
                    ? t('connectors.expiresInDays', { date: g.expiresOn, days: g.daysRemaining })
                    : t('connectors.expiresOnDate', { date: g.expiresOn }),
            );
        }
        if (gSyncTime) gMetaParts.push(t('connectors.lastSynced', { time: gSyncTime }));
        if (g.rateLimitedUntil) {
            const retrySec = Math.max(1, Math.ceil((g.rateLimitedUntil - Date.now()) / 1000));
            gMetaParts.push(t('connectors.retryInSeconds', { seconds: retrySec }));
        }
        const gWarning = g.state === 'expiring-soon' && g.expiresOn
            ? (g.daysRemaining !== null && g.daysRemaining <= 0
                ? t('connectors.garminExpiredWarning', { date: g.expiresOn })
                : t('connectors.garminExpiringWarning', { date: g.expiresOn, days: g.daysRemaining ?? 0 }))
            : null;
        const gError = this._feedback.garmin ?? g.lastError;

        const icuSyncTime = fmtSyncTime(icu.lastSyncAt);
        const icuMetaParts = [];
        if (icu.connected || icu.athleteId !== '0') {
            icuMetaParts.push(`${t('connectors.athleteId')}: ${icu.athleteId}`);
        }
        if (icuSyncTime) icuMetaParts.push(t('connectors.lastSynced', { time: icuSyncTime }));
        if (icu.rateLimitedUntil) {
            const retrySec = Math.max(1, Math.ceil((icu.rateLimitedUntil - Date.now()) / 1000));
            icuMetaParts.push(t('connectors.retryInSeconds', { seconds: retrySec }));
        }
        const icuError = this._feedback.intervals ?? icu.lastError;

        const plat = this._platform ?? defaultPlatform;
        const webNotice = !plat.desktop && !plat.android
            ? `<p class="connector-card__notice connector-card__notice--platform" role="note" data-connectors-web-notice>${esc(t('connectors.webCorsNotice'))}</p>`
            : '';

        this.innerHTML = `
            ${webNotice}
            <div class="connectors-grid">
                <article class="connector-card" data-connector="garmin">
                    <div class="connector-card__head">
                        <div class="connector-card__title-group">
                            <h3 class="connector-card__title">${esc(t('connectors.garminTitle'))}</h3>
                            <span class="connector-card__subtitle">${esc(t('connectors.garminSubtitle'))}</span>
                        </div>
                        <span class="connector-status" data-garmin-status data-connector-status="${esc(g.state)}">${esc(statusLabel(g.state))}</span>
                    </div>

                    <p class="connector-card__notice" data-garmin-notice>${esc(t('connectors.garminPersonalUseNotice'))}</p>

                    <details class="connector-guide"${g.state === 'disconnected' ? ' open' : ''}>
                        <summary>${esc(t('connectors.guide'))}</summary>
                        <ol><li>${esc(t('connectors.garminGuide1'))}</li><li>${esc(t('connectors.garminGuide2'))}</li><li>${esc(t('connectors.garminGuide3'))}</li><li>${esc(t('connectors.garminGuide4'))}</li></ol>
                    </details>

                    ${gMetaParts.length ? `<p class="connector-card__meta">${esc(gMetaParts.join(' · '))}</p>` : ''}
                    ${gWarning ? `<p class="connector-card__warn" role="status" data-garmin-warning>${esc(gWarning)}</p>` : ''}
                    ${gError ? `<p class="connector-card__error" role="alert" data-garmin-error>${esc(gError)}</p>` : ''}

                    <form class="connector-card__form" data-connector-form="garmin" autocomplete="off">
                        <div class="connector-card__fields">
                            <label class="connector-field">
                                <span class="connector-field__label">${esc(t('connectors.garminKeyLabel'))}</span>
                                <input
                                    type="password"
                                    class="input connector-field__input"
                                    data-garmin-key
                                    autocomplete="off"
                                    spellcheck="false"
                                    placeholder="${esc(g.connected ? t('connectors.keyStoredPlaceholder') : t('connectors.garminKeyPlaceholder'))}"
                                    aria-label="${esc(t('connectors.garminKeyLabel'))}"
                                />
                            </label>
                            <label class="connector-field connector-field--narrow">
                                <span class="connector-field__label">${esc(t('connectors.garminExpiryLabel'))}</span>
                                <input
                                    type="date"
                                    class="input connector-field__input"
                                    data-garmin-expiry
                                    value="${esc(g.expiresOn ?? '')}"
                                    aria-label="${esc(t('connectors.garminExpiryLabel'))}"
                                />
                            </label>
                        </div>
                        <div class="connector-card__actions">
                            <button type="submit" class="btn btn--secondary" data-garmin-connect ${garminBusy ? 'disabled' : ''}>
                                ${esc(g.connected ? t('connectors.updateKey') : t('connectors.connect'))}
                            </button>
                            <button
                                type="button"
                                class="btn btn--secondary"
                                data-connector-action="garmin-sync"
                                data-garmin-sync
                                ${!g.connected || garminBusy ? 'disabled' : ''}
                            >${esc(garminBusy ? t('connectors.syncing') : t('connectors.syncNow'))}</button>
                            <button
                                type="button"
                                class="btn btn--secondary connector-btn--danger"
                                data-connector-action="garmin-disconnect"
                                data-garmin-disconnect
                                ${(!g.connected && g.state !== 'revoked') || garminBusy ? 'disabled' : ''}
                            >${esc(t('connectors.disconnectWipe'))}</button>
                        </div>
                    </form>
                    ${g.connected && this.controller.garminHistory ? this._historyHtml(garminBusy) : ''}
                </article>

                <article class="connector-card" data-connector="intervals">
                    <div class="connector-card__head">
                        <div class="connector-card__title-group">
                            <h3 class="connector-card__title">${esc(t('connectors.intervalsTitle'))}</h3>
                            <span class="connector-card__subtitle">${esc(t('connectors.intervalsSubtitle'))}</span>
                        </div>
                        <span class="connector-status" data-intervals-status data-connector-status="${esc(icu.state)}">${esc(statusLabel(icu.state))}</span>
                    </div>

                    <details class="connector-guide"${icu.state === 'disconnected' ? ' open' : ''}>
                        <summary>${esc(t('connectors.guide'))}</summary>
                        <ol><li>${esc(t('connectors.intervalsGuide1'))}</li><li>${esc(t('connectors.intervalsGuide2'))}</li><li>${esc(t('connectors.intervalsGuide3'))}</li><li>${esc(t('connectors.intervalsGuide4'))}</li></ol>
                    </details>
                    ${icuMetaParts.length ? `<p class="connector-card__meta">${esc(icuMetaParts.join(' · '))}</p>` : ''}
                    ${icuError ? `<p class="connector-card__error" role="alert" data-intervals-error>${esc(icuError)}</p>` : ''}

                    <form class="connector-card__form" data-connector-form="intervals" autocomplete="off">
                        <div class="connector-card__fields">
                            <label class="connector-field">
                                <span class="connector-field__label">${esc(t('connectors.intervalsKeyLabel'))}</span>
                                <input
                                    type="password"
                                    class="input connector-field__input"
                                    data-intervals-key
                                    autocomplete="off"
                                    spellcheck="false"
                                    placeholder="${esc(icu.connected ? t('connectors.keyStoredPlaceholder') : t('connectors.intervalsKeyPlaceholder'))}"
                                    aria-label="${esc(t('connectors.intervalsKeyLabel'))}"
                                />
                            </label>
                            <label class="connector-field connector-field--narrow">
                                <span class="connector-field__label">${esc(t('connectors.athleteId'))}</span>
                                <input
                                    type="text"
                                    class="input connector-field__input connector-field__input--mono"
                                    data-intervals-athlete
                                    autocomplete="off"
                                    spellcheck="false"
                                    value="${esc(icu.athleteId ?? '0')}"
                                    placeholder="0"
                                    aria-label="${esc(t('connectors.athleteId'))}"
                                />
                            </label>
                        </div>
                        <div class="connector-card__actions">
                            <button type="submit" class="btn btn--secondary" data-intervals-connect ${icuBusy ? 'disabled' : ''}>
                                ${esc(icu.connected ? t('connectors.updateKey') : t('connectors.connect'))}
                            </button>
                            <button
                                type="button"
                                class="btn btn--secondary"
                                data-connector-action="intervals-sync"
                                data-intervals-sync
                                ${!icu.connected || icuBusy ? 'disabled' : ''}
                            >${esc(icuBusy ? t('connectors.syncing') : t('connectors.syncNow'))}</button>
                            <button
                                type="button"
                                class="btn btn--secondary connector-btn--danger"
                                data-connector-action="intervals-disconnect"
                                data-intervals-disconnect
                                ${(!icu.connected && icu.state !== 'revoked') || icuBusy ? 'disabled' : ''}
                            >${esc(t('connectors.disconnectWipe'))}</button>
                        </div>
                    </form>
                </article>
            </div>
        `;
    }
}

if (!customElements.get('connectors-settings')) {
    customElements.define('connectors-settings', ConnectorsSettings);
}

export { ConnectorsSettings };
