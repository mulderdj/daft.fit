// @ts-check
//
// <rider-setup>: a short setup for a new rider, after Start on the welcome
// screen (or when a rider is added on this device; Settings > About sets up
// again). Five steps, each one skippable, "Later" anywhere:
//   you (name, photo, language, units), sport, your numbers (weight, FTP,
//   threshold pace and heart rate), privacy and sharing, look (theme, maps).
// Each step is saved as it is left, into the settings the app already has:
// nothing new is kept, and all of it can be changed in Settings later.
//

import { xf } from '../functions.js';
import { db } from '../db.js';
import { models } from '../models/models.js';
import { riders } from '../riders.js';
import { resizeAvatarFile } from '../avatar.js';
import { t, getLocale, setLocale, onLocaleChange, SUPPORTED_LOCALES, LOCALE_LABELS } from '../i18n/index.js';
import { sportsChoice, setSportsChoice } from '../sports-choice.js';
import { thresholds } from '../training/rider-thresholds.js';
import { sharing, sharePosts } from '../daft-backend/index.js';
import { SUGGESTED_ENDPOINTS } from '../daft-protocol/share-endpoints.js';
import { sharesAvatar, setSharesAvatar } from './circle-avatar.js';
import { mapTone, setMapTone } from './map-tone.js';
import { esc } from './training/format.js';

const STEPS = /** @type {const} */ (['you', 'sport', 'numbers', 'privacy', 'look']);
const DONE = 'setup:done';
const MIGRATED = 'daft:setup-migrated';
const WELCOMED = 'daft:welcome-skipped';
const KG_PER_LB = 0.453592;
const M_PER_MILE = 1609.344;

/** The localStorage key of a rider's own setting (riders.key, for any rider). @param {string} id @param {string} k */
const keyOf = (id, k) => (id === riders.DEFAULT_ID ? k : `rider:${id}:${k}`);
const get = (/** @type {string} */ k) => { try { return localStorage.getItem(k); } catch { return null; } };
const put = (/** @type {string} */ k, /** @type {string} */ v) => { try { localStorage.setItem(k, v); } catch { /* private mode */ } };

/** Whether this rider still has the setup to do. */
function needsSetup() {
    return get(keyOf(riders.current().id, DONE)) !== '1';
}

/**
 * Riders who were here before the setup existed never see it: once, on the
 * first start of this version on a device someone already used.
 */
function settleEarlierRiders() {
    if(get(MIGRATED) === '1') return;
    if(get(WELCOMED) === '1') for(const r of riders.list()) put(keyOf(r.id, DONE), '1');
    put(MIGRATED, '1');
}

/** "4:30" (or "270") as seconds; null when empty or not a time. @param {string} raw */
function parsePace(raw) {
    const s = String(raw ?? '').trim();
    if(!s) return null;
    const m = /^(\d{1,2}):([0-5]\d)$/.exec(s);
    const v = m ? Number(m[1]) * 60 + Number(m[2]) : Number(s);
    return Number.isFinite(v) && v > 0 ? v : null;
}
/** @param {number | null | undefined} s */
const fmtPace = s => (s ? `${Math.floor(s / 60)}:${String(Math.round(s % 60)).padStart(2, '0')}` : '');

class RiderSetup extends HTMLElement {
    connectedCallback() {
        if(this.$dialog) return;
        settleEarlierRiders();
        this.innerHTML = '<dialog class="welcome setup" aria-labelledby="setup-title"></dialog>';
        this.$dialog = /** @type {HTMLDialogElement} */ (this.querySelector('dialog'));
        this.step = 0;
        this.$dialog.addEventListener('click', e => this.onClick(e));
        this.$dialog.addEventListener('change', e => this.onChange(e));
        this.$dialog.addEventListener('submit', e => { e.preventDefault(); this.next(); });
        // Escape: the same as Later
        this.$dialog.addEventListener('cancel', e => { e.preventDefault(); this.later(); });
        // another language: drawn again in it, what was typed kept (saved first)
        this._offLocale = onLocaleChange(() => { if(this.$dialog?.open) { this.save(); this.render(); } });
        // a ride starting closes it: riding comes first
        xf.sub('watch:started', () => this.close());
        // the welcome screen's Start: a new rider sets up; a rider added later too (the app restarts for them)
        xf.sub('welcome:started', () => { if(needsSetup()) this.open(); });
        if(get(WELCOMED) === '1' && needsSetup()) queueMicrotask(() => this.open());
    }

    disconnectedCallback() {
        this._offLocale?.();
    }

    /** Opens it at the first step. @param {{again?: boolean}} [opts] Settings > About: set up again */
    open({again = false} = {}) {
        this.step = 0;
        this.again = again;
        this.render();
        if(!this.$dialog.open) {
            try { this.$dialog.showModal(); } catch { this.$dialog.setAttribute('open', ''); }
        }
    }

    close() {
        if(this.$dialog?.open) this.$dialog.close();
        else this.$dialog?.removeAttribute('open');
    }

    /** Done for now: not asked again (Settings has it all, and About sets up again). */
    later() {
        put(keyOf(riders.current().id, DONE), '1');
        this.close();
    }

    /** Saves this step and goes on; after the last, done. */
    next() {
        this.save();
        if(this.step >= STEPS.length - 1) { this.later(); xf.dispatch('ui:toast', t('setup.done')); return; }
        this.step += 1;
        this.render();
    }

    /** @param {Event} e */
    onClick(e) {
        const el = /** @type {Element} */ (e.target);
        if(el.closest('[data-setup-later]')) return this.later();
        if(el.closest('[data-setup-back]')) { this.save(); this.step = Math.max(0, this.step - 1); this.render(); }
    }

    /** @param {Event} e */
    async onChange(e) {
        const el = /** @type {HTMLInputElement} */ (e.target);
        // language and units: at once, so the next steps speak them
        if(el.name === 'language') { setLocale(el.value); return; }
        if(el.name === 'units') {
            if((db.measurement ?? 'metric') !== el.value) xf.dispatch('ui:measurement-switch');
            // what was typed on this step stays: saved before it is drawn again
            this.save();
            this.render();
            return;
        }
        if(el.name === 'sport') { setSportsChoice(/** @type {import('../sports-choice.js').SportsChoice} */ (el.value)); return; }
        if(el.name === 'photo' && el.files?.[0]) {
            const note = this.$dialog.querySelector('[data-photo-note]');
            try {
                riders.setAvatar(riders.current().id, await resizeAvatarFile(el.files[0]));
                if(note) note.textContent = t('setup.photoSet');
            } catch(err) {
                if(note) note.textContent = err instanceof Error ? err.message : String(err);
            }
        }
    }

    /** What the step holds, into the app's own settings. */
    save() {
        const form = /** @type {HTMLFormElement | null} */ (this.$dialog.querySelector('form'));
        if(!form) return;
        const fd = new FormData(form);
        const val = (/** @type {string} */ k) => String(fd.get(k) ?? '').trim();
        const num = (/** @type {string} */ k) => { const n = Number(val(k).replace(',', '.')); return val(k) && Number.isFinite(n) && n > 0 ? n : null; };
        const imperial = db.measurement === 'imperial';
        switch(STEPS[this.step]) {
        case 'you': {
            const name = val('name');
            if(name && name !== riders.current().name) riders.rename(riders.current().id, name);
            break;
        }
        case 'numbers': {
            const w = num('weight');
            if(w) xf.dispatch('ui:weight-set', Math.round(imperial ? w * KG_PER_LB : w));
            const ftp = num('ftp');
            if(ftp) xf.dispatch('ui:ftp-set', Math.round(ftp));
            const own = thresholds.own();
            const pace = parsePace(val('pace'));
            thresholds.setOwn({
                cycling: num('hrCycling') ?? own.cycling,
                running: num('hrRunning') ?? own.running,
                runningPace: pace ? Math.round(imperial ? (pace * 1000) / M_PER_MILE : pace) : own.runningPace,
            });
            break;
        }
        case 'privacy': {
            const s = sharePosts.getSettings();
            const audience = val('audience');
            sharePosts.setSettings({...s, ...(audience ? {defaultAudience: audience, audienceChosen: true} : {}), trimM: Number(val('trimM') || s.trimM)});
            setSharesAvatar(fd.get('circleAvatar') === 'on');
            if(fd.get('suggested') === 'on') {
                const ep = sharing.getEndpoints();
                sharing.setEndpoints({
                    relays: [...new Set([...ep.relays, ...SUGGESTED_ENDPOINTS.relays])],
                    blossom: [...new Set([...ep.blossom, ...SUGGESTED_ENDPOINTS.blossom])],
                    onlyMyHosts: ep.onlyMyHosts,
                    peerRelays: ep.peerRelays,
                });
            }
            break;
        }
        case 'look': {
            const theme = val('theme');
            if(theme) xf.dispatch('sources', {theme});
            if(val('mapTone')) setMapTone(val('mapTone'));
            break;
        }
        default: break;
        }
    }

    /** @param {string} name @param {Array<[string, string]>} options @param {string} chosen */
    radios(name, options, chosen) {
        return `<div class="setup__choices" role="radiogroup">${options.map(([v, label]) => `<label class="setup__choice">
            <input type="radio" name="${name}" value="${esc(v)}"${v === chosen ? ' checked' : ''}> <span>${esc(label)}</span></label>`).join('')}</div>`;
    }

    /** @param {string} name @param {string} label @param {string} value @param {string} unit @param {string} hint @param {string} [mode] */
    field(name, label, value, unit, hint, mode = 'numeric') {
        return `<label class="field setup__field"><span>${esc(label)}</span>
            <span class="setup__input"><input class="input" name="${name}" inputmode="${mode}" autocomplete="off" value="${esc(value)}" aria-describedby="${name}-hint">${unit ? `<span>${esc(unit)}</span>` : ''}</span>
            <small class="welcome__note" id="${name}-hint">${esc(hint)}</small></label>`;
    }

    stepHtml() {
        const imperial = db.measurement === 'imperial';
        const sport = sportsChoice();
        switch(STEPS[this.step]) {
        case 'you': return `
            <label class="field setup__field"><span>${esc(t('setup.name'))}</span><input class="input" name="name" autocomplete="name" maxlength="60" value="${esc(riders.current().name)}"></label>
            <label class="field setup__field"><span>${esc(t('setup.photo'))}</span><input class="input" type="file" name="photo" accept="image/*"><small class="welcome__note" data-photo-note>${esc(t('setup.photoHint'))}</small></label>
            <label class="field setup__field"><span>${esc(t('settings.language'))}</span><select class="input" name="language">${SUPPORTED_LOCALES.map(l =>
                `<option value="${l}"${l === getLocale() ? ' selected' : ''}>${esc(/** @type {any} */ (LOCALE_LABELS)[l] ?? l)}</option>`).join('')}</select></label>
            <fieldset class="setup__set"><legend>${esc(t('setup.units'))}</legend>${this.radios('units', [['metric', t('setup.metric')], ['imperial', t('setup.imperial')]], imperial ? 'imperial' : 'metric')}</fieldset>`;
        case 'sport': return `
            <fieldset class="setup__set"><legend>${esc(t('setup.sportQ'))}</legend>${this.radios('sport', [['cycling', t('settings.sports.cycling')], ['running', t('settings.sports.running')], ['both', t('settings.sports.both')]], sport)}</fieldset>
            <p class="welcome__note">${esc(t('setup.sportHint'))}</p>`;
        case 'numbers': {
            const own = thresholds.own();
            const w = Number(db.weight ?? models.weight.default);
            const pace = own.runningPace ? (imperial ? (own.runningPace * M_PER_MILE) / 1000 : own.runningPace) : null;
            return `
            ${this.field('weight', t('setup.weight'), w ? String(Math.round(imperial ? w / KG_PER_LB : w)) : '', imperial ? 'lb' : 'kg', t('setup.weightHint'), 'decimal')}
            ${sport !== 'running' ? this.field('ftp', t('setup.ftp'), db.ftp ? String(db.ftp) : '', 'W', t('setup.ftpHint')) : ''}
            ${sport !== 'cycling' ? this.field('pace', t('setup.pace'), fmtPace(pace), imperial ? '/mi' : '/km', t('setup.paceHint'), 'text') : ''}
            ${sport !== 'running' ? this.field('hrCycling', t('setup.hrCycling'), own.cycling ? String(own.cycling) : '', 'bpm', t('setup.hrHint')) : ''}
            ${sport !== 'cycling' ? this.field('hrRunning', t('setup.hrRunning'), own.running ? String(own.running) : '', 'bpm', t('setup.hrHint')) : ''}
            <p class="welcome__note">${esc(t('setup.numbersLater'))}</p>`;
        }
        case 'privacy': {
            const s = sharePosts.getSettings();
            // the rider's own distance is always among them, so Next never changes it unasked
            const trims = [...new Set([0, 200, 300, 500, 1000, s.trimM])].sort((a, b) => a - b);
            return `
            <fieldset class="setup__set"><legend>${esc(t('setup.audienceQ'))}</legend>${this.radios('audience', [
                ['private', t('setup.audience.private')], ['mutual', t('setup.audience.mutual')], ['circle', t('setup.audience.circle')], ['public', t('setup.audience.public')]], s.defaultAudience)}</fieldset>
            <label class="field setup__field"><span>${esc(t('setup.trim'))}</span><select class="input" name="trimM">${trims.map(m =>
                `<option value="${m}"${m === s.trimM ? ' selected' : ''}>${esc(m ? t('setup.trimM', {m}) : t('setup.trimNone'))}</option>`).join('')}</select>
                <small class="welcome__note">${esc(t('setup.trimHint'))}</small></label>
            <label class="rm--check setup__check"><input type="checkbox" name="circleAvatar"${sharesAvatar() ? ' checked' : ''}> <span>${esc(t('share.avatar'))}</span></label>
            <label class="rm--check setup__check"><input type="checkbox" name="suggested"> <span>${esc(t('setup.suggested'))}<small class="welcome__note">${esc(t('setup.suggestedHint'))}</small></span></label>`;
        }
        default: {
            const theme = db.sources?.theme ?? 'DARK';
            return `
            <fieldset class="setup__set"><legend>${esc(t('settings.theme'))}</legend>${this.radios('theme', [
                ['DARK', t('setup.theme.dark')], ['WHITE', t('setup.theme.light')], ['OUTDOOR', t('setup.theme.outdoor')], ['AUTO', t('setup.theme.auto')]], theme)}</fieldset>
            <fieldset class="setup__set"><legend>${esc(t('settings.mapTone'))}</legend>${this.radios('mapTone', [
                ['auto', t('settings.mapTone.auto')], ['light', t('settings.mapTone.light')], ['dark', t('settings.mapTone.dark')]], mapTone())}</fieldset>
            <p class="welcome__note">${esc(t('setup.connectHint'))}</p>`;
        }
        }
    }

    render() {
        const n = this.step, last = n === STEPS.length - 1;
        this.$dialog.innerHTML = `
            <form class="welcome__box setup__box" novalidate>
                <p class="setup__count" aria-hidden="true">${STEPS.map((_, i) => `<i${i === n ? ' class="is-on"' : i < n ? ' class="is-done"' : ''}></i>`).join('')}</p>
                <h2 class="welcome__title" id="setup-title">${esc(t(`setup.title.${STEPS[n]}`))}</h2>
                <p class="welcome__lead">${esc(t(`setup.lead.${STEPS[n]}`))}</p>
                <p class="welcome__note">${esc(t('setup.step', {n: n + 1, of: STEPS.length}))}</p>
                ${this.stepHtml()}
                <div class="setup__actions">
                    ${n > 0 ? `<button type="button" class="btn btn--secondary" data-setup-back>${esc(t('setup.back'))}</button>` : ''}
                    <button type="submit" class="btn btn--primary">${esc(t(last ? 'setup.finish' : 'setup.next'))}</button>
                </div>
                <button type="button" class="btn btn--quiet setup__later" data-setup-later>${esc(t('setup.later'))}</button>
            </form>`;
        /** @type {HTMLElement | null} */ (this.$dialog.querySelector('input:not([type=hidden]):not([type=file]), select'))?.focus();
    }
}

if(!customElements.get('rider-setup')) customElements.define('rider-setup', RiderSetup);

export { RiderSetup, needsSetup, settleEarlierRiders, parsePace, STEPS };
