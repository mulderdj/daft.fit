// @ts-check
//
// The Share dialog of a ride (Phase 9): who sees it (Public and any of the
// rider's circles, several at once), what goes along, and in plain words what
// each of them gets, before anything leaves. Settings, circles and servers
// are in Account, Sharing.
//
// Each audience starts from its own switches. A switch all of them have the
// same way shows that; one they differ on shows a dash ("as each has it")
// until the rider sets it for this ride, for all of them.
//

import { t } from '../i18n/index.js';
import { xf } from '../functions.js';
import { shareRide, isPhoneRide, loadRide, canAskPhone } from './share-actions.js';
import { redactForShare, DYNAMICS_KEYS, SENSOR_KEYS } from '../daft-protocol/share-privacy.js';
import { GROUPS, FILE_ONLY, CIRCLE_ONLY, LIVE_ONLY, HINTS } from './share-switches.js';
// the dialog is itself loaded on demand, so the backend can come along statically
import { sharing, sharePosts, shareCircles } from '../daft-backend/index.js';
import { rideToShare } from '../daft-backend/share-posts.js';
import { shrinkPhotos } from './photo-shrink.js';
import { sharedWith } from './shared-with.js';

/** the audiences chosen last time, so a rider who always shares with the same circle doesn't choose again */
const LAST_KEY = 'daft.share.lastTo';

/** @param {unknown} s */
const esc = (s) => String(s ?? '').replace(/[&<>"']/g, (c) => /** @type {Record<string, string>} */ ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[c] ?? c);

/**
 * What a choice shares, in words: from the redaction the rider would get.
 * @param {import('../daft-protocol/share-privacy.js').RedactedRide | null} r @param {boolean} withFile
 */
function sharesText(r, withFile) {
  if (!r) return t('share.sharesNothing');
  const parts = [t('share.partSummary')];
  if (r.audience === 'circle') parts.unshift(t('share.partName'));
  if (r.summary.avgPowerW !== undefined) parts.push(t('share.partPower'));
  if (r.summary.avgHrBpm !== undefined) parts.push(t('share.partHr'));
  if (r.summary.tss !== undefined) parts.push(t('share.partLoad'));
  if (r.summary.thresholds) parts.push(t('share.partThresholds'));
  if (r.summary.gear) parts.push(t('share.partGear'));
  if (r.summary.notes) parts.push(t('share.partNotes'));
  if (r.hasRoute) parts.push(t('share.partRoute'));
  if (withFile && r.samples.length) {
    const has = (/** @type {readonly string[]} */ keys) => r.samples.some((s) => keys.some((k) => s[k] != null));
    const streams = /** @type {Array<[readonly string[], string]>} */ ([[['power'], 'share.partPower'], [['heartRate'], 'share.partHr'],
      [['cadence'], 'share.partCadence'], [['speed', 'distance'], 'share.partSpeed'], [['altitude'], 'share.partElevation'],
      [DYNAMICS_KEYS, 'share.partDynamics'], [SENSOR_KEYS, 'share.partSensors']])
      .filter(([keys]) => has(keys)).map(([, label]) => t(label));
    if (r.laps.length) streams.push(t('share.partLaps'));
    parts.push(streams.length ? t('share.partFileWith', { what: streams.join(', ') }) : t('share.partFile'));
  }
  return t('share.shares', { what: parts.join(', ') });
}

/**
 * Which switches mean something for this ride: no "running dynamics" on a
 * ride without them. Null: not known (a phone's ride), all of them.
 * @param {Awaited<ReturnType<typeof loadRide>>} ride
 * @returns {Set<string> | null}
 */
function relevant(ride) {
  if (!ride) return null;
  const s = ride.samples ?? [];
  const has = (/** @type {readonly string[]} */ keys) => s.some((x) => keys.some((k) => x[k] != null));
  const out = new Set(['load']);
  if (s.length) out.add('file');
  if (has(['power']) || ride.summary.avgPowerW > 0 || ride.summary.avgPower > 0) out.add('power');
  if (has(['heartRate']) || ride.summary.avgHr > 0 || ride.summary.avgHrBpm > 0) out.add('hr');
  if (has(['cadence'])) out.add('cadence');
  if (has(['speed', 'distance'])) out.add('speed');
  if (has(['altitude'])) out.add('elevation');
  if (has(['lat'])) out.add('gps');
  if ((ride.laps ?? []).length || ride.workout) out.add('laps');
  if (has(DYNAMICS_KEYS)) out.add('dynamics');
  if (has(SENSOR_KEYS)) out.add('sensors');
  if (out.has('power') || out.has('hr')) out.add('thresholds');
  if (ride.gear) out.add('gear');
  if (String(ride.summary.notes ?? '').trim()) out.add('notes');
  return out;
}

/**
 * Opens the dialog for one ride. Resolves once it closes.
 * @param {string} rideId
 */
async function openShareDialog(rideId) {
  if (typeof document === 'undefined') return;
  const phone = await isPhoneRide(rideId);
  if (phone && !(await canAskPhone())) {
    xf.dispatch('ui:toast', { text: t('share.phoneNoScope'), tone: 'warn', duration: 8000 });
    return;
  }
  const ride = phone ? null : await loadRide(rideId);
  const servers = sharing.getEndpoints();
  const circles = shareCircles.list().filter((c) => c.status === 'active');
  const shared = phone ? [] : sharedWith(rideId);
  const shows = relevant(ride);
  // mutual follows: the rider's hidden circle (share-circles.js), shown as its own audience
  const mutualKey = shareCircles.mutualId ? `circle:${shareCircles.mutualId()}` : '';
  const audiences = [{ key: 'public', name: t('share.public') },
    ...(mutualKey ? [{ key: mutualKey, name: `${t('follow.mutualAudience')} (${shareCircles.mutuals().length})` }] : []),
    ...circles.map((c) => ({ key: `circle:${c.id}`, name: c.name }))];
  /** @type {string[]} */
  let last = [];
  try { last = JSON.parse(localStorage.getItem(LAST_KEY) ?? '[]'); } catch { /* none yet */ }
  const startWith = new Set((Array.isArray(last) ? last : []).filter((k) => audiences.some((a) => a.key === k)));
  // nothing chosen before: who new shares go to (Mutual by default once there is a relay)
  if (!startWith.size) {
    const def = sharePosts.getSettings().defaultAudience;
    if (def === 'mutual' && mutualKey) startWith.add(mutualKey);
    else if (def === 'public') startWith.add('public');
    else if (def === 'circle') for (const c of circles) startWith.add(`circle:${c.id}`);
  }

  /** @type {HTMLDialogElement | null} */
  let dlg = document.querySelector('#dialog--share');
  if (!dlg) {
    dlg = document.createElement('dialog');
    dlg.id = 'dialog--share';
    dlg.className = 'dialog confirm-dialog share-dialog';
    dlg.setAttribute('aria-labelledby', 'share-dialog-title');
    document.body.append(dlg);
  }
  const d = dlg;
  const noServers = !phone && servers.relays.length === 0;
  const box = (/** @type {string} */ cat, /** @type {string} */ label) => {
    const hint = HINTS[/** @type {keyof typeof HINTS} */ (cat)];
    return `<label class="rm--check" data-cat-row="${cat}"><input type="checkbox" name="cat" value="${cat}"> <span>${esc(t(label))}${hint ? `<small class="share-dialog__hint">${esc(t(hint))}</small>` : ''}</span></label>`;
  };
  d.innerHTML = `
    <h2 id="share-dialog-title" class="card__title">${esc(t('share.title'))}</h2>
    ${shared.length ? `<div class="share-dialog__shared" data-share-shared>
      <p class="rm--note">${esc(t('share.sharedWith', { who: shared.map((x) => x.name).join(', ') }))}</p>
      <ul class="rm--list">${shared.map((x) => `<li>${esc(x.name)}
        <button type="button" class="btn rm--btn rm--quiet btn--quiet" data-share="unshare" data-key="${esc(x.key)}">${esc(t('share.takeBack'))}</button></li>`).join('')}</ul>
    </div>` : ''}
    ${noServers ? `<p class="confirm-dialog__msg">${esc(t('share.noRelays'))}</p>` : `
    <form method="dialog" class="rm--form" data-share-form>
      <fieldset class="rm--choices share-dialog__who">
        <legend>${esc(t('share.who'))}</legend>
        ${audiences.map((a) => `<label class="rm--check"><input type="checkbox" name="to" value="${esc(a.key)}" ${startWith.has(a.key) ? 'checked' : ''}> <span>${esc(a.name)}</span></label>`).join('')}
      </fieldset>
      <fieldset class="rm--choices share-dialog__what" data-share-cats>
        <legend>${esc(t('share.thisRide'))}</legend>
        ${box('file', 'share.catFile')}
        ${phone ? '' : GROUPS.map((g) => `<div class="share-dialog__group" data-share-group="${g.id}">
          <p class="share-dialog__group-title">${esc(t(g.label))}</p>
          ${g.cats.map(([cat, label]) => box(cat, label)).join('')}
        </div>`).join('')}
        <p class="rm--note" data-share-mixed hidden>${esc(t('share.mixedNote'))}</p>
      </fieldset>
      ${phone ? '' : `<label class="field share-dialog__photos">${esc(t('share.photos'))}
        <input type="file" name="photos" accept="image/*" multiple>
        <small class="share-dialog__hint">${esc(t('share.photosHint'))}</small></label>`}
      <div class="share-dialog__shares" data-share-what role="status" aria-live="polite"></div>
      <p class="rm--note">${esc(phone ? t('share.viaPhone') : t('share.copiesNote'))}</p>
    </form>`}
    <div class="confirm-dialog__actions">
      <button type="button" class="btn btn--secondary" data-share="cancel">${esc(t('common.cancel'))}</button>
      ${noServers ? '' : `<button type="button" class="btn btn--primary" data-share="ok">${esc(phone ? t('share.askPhone') : t('share.shareBtn'))}</button>`}
    </div>`;

  const form = /** @type {HTMLFormElement | null} */ (d.querySelector('[data-share-form]'));
  const okBtn = /** @type {HTMLButtonElement | null} */ (d.querySelector('[data-share="ok"]'));
  const cats = () => (form ? /** @type {HTMLInputElement[]} */ ([...form.querySelectorAll('input[name="cat"]')]) : []);
  /** what the rider set for this ride, for all chosen audiences */
  /** @type {Map<string, boolean>} */
  const set = new Map();
  const chosen = () => (form ? /** @type {HTMLInputElement[]} */ ([...form.querySelectorAll('input[name="to"]:checked')]).map((i) => i.value) : []);
  /** an audience's switches for this ride: its own, then what was set here @param {string} key */
  const effective = (key) => {
    const base = key.startsWith('circle:') ? shareCircles.categoriesOf(key.slice(7)) : sharePosts.getSettings().categories.public;
    /** @type {Record<string, boolean>} */
    const out = { ...base, ...Object.fromEntries(set) };
    if (!key.startsWith('circle:')) for (const c of CIRCLE_ONLY) out[c] = false;
    if (shows && !shows.has('file')) out.file = false;   // an imported ride without its file here
    return out;
  };
  /** one share per chosen audience @param {string} key */
  const choiceFor = (key) => {
    const e = effective(key);
    const categories = phone ? undefined : e;   // phone rides: the phone uses the circle's own switches
    return key.startsWith('circle:')
      ? { audience: /** @type {const} */ ('circle'), circle: key.slice(7), withFile: !!e.file, categories }
      : { audience: /** @type {const} */ ('public'), withFile: !!e.file, categories };
  };

  const sync = () => {
    if (!form) return;
    const keys = chosen();
    const all = keys.map(effective);
    let mixed = false;
    for (const i of cats()) {
      const cat = i.value;
      const vals = all.map((e) => !!e[cat]);
      const on = vals.length > 0 && vals.every(Boolean), off = vals.every((v) => !v);
      i.checked = on;
      i.indeterminate = !on && !off;
      if (i.indeterminate) mixed = true;
      const onlyPublic = keys.length > 0 && keys.every((k) => !k.startsWith('circle:'));
      const fileOff = all.length > 0 && all.every((e) => !e.file);
      i.disabled = !keys.length || (CIRCLE_ONLY.has(cat) && onlyPublic) || (FILE_ONLY.has(cat) && fileOff) || (cat === 'file' && !!shows && !shows.has('file'));
      const row = /** @type {HTMLElement} */ (i.closest('label'));
      if (cat === 'file' && shows && !shows.has('file') && !row.querySelector('small')) {
        row.querySelector('span')?.insertAdjacentHTML('beforeend', `<small class="share-dialog__hint">${esc(t('share.hintNoFile'))}</small>`);
      }
      row.hidden = (!!shows && !shows.has(cat) && cat !== 'file') || (CIRCLE_ONLY.has(cat) && onlyPublic) || LIVE_ONLY.has(cat);
    }
    for (const g of form.querySelectorAll('[data-share-group]')) {
      /** @type {HTMLElement} */ (g).hidden = ![...g.querySelectorAll('[data-cat-row]')].some((r) => !/** @type {HTMLElement} */ (r).hidden);
    }
    const note = /** @type {HTMLElement | null} */ (form.querySelector('[data-share-mixed]'));
    if (note) note.hidden = !mixed;
    if (okBtn) {
      okBtn.disabled = !keys.length;
      okBtn.textContent = phone ? t('share.askPhone') : keys.length > 1 ? t('share.shareWith', { n: keys.length }) : t('share.shareBtn');
    }
    describe(keys);
  };
  const describe = (/** @type {string[]} */ keys) => {
    const what = d.querySelector('[data-share-what]');
    if (!what) return;
    if (!keys.length) { what.innerHTML = `<p class="rm--note">${esc(t('share.chooseWho'))}</p>`; return; }
    if (!ride) { what.innerHTML = ''; return; }
    const s = sharePosts.getSettings();
    what.innerHTML = keys.map((key) => {
      const c = choiceFor(key);
      const settings = { ...s, categories: { ...s.categories, [c.audience]: { ...s.categories[c.audience], ...c.categories } } };
      const r = redactForShare(rideToShare(ride.summary, ride), ride.samples, c.audience, settings);
      const name = audiences.find((a) => a.key === key)?.name ?? '';
      return `<p class="rm--note"><strong>${esc(name)}</strong>: ${esc(sharesText(r, c.withFile))}</p>`;
    }).join('');
  };
  form?.addEventListener('change', (e) => {
    const i = /** @type {HTMLInputElement} */ (e.target);
    if (i.name === 'cat') set.set(i.value, i.checked);
    sync();
  });
  sync();

  return new Promise((resolve) => {
    const done = () => { d.removeEventListener('click', onClick); if (d.open) d.close(); resolve(undefined); };
    const onClick = async (/** @type {Event} */ e) => {
      const act = /** @type {Element} */ (e.target).closest?.('[data-share]')?.getAttribute('data-share');
      if (!act) return;
      if (act === 'cancel') return done();
      if (act === 'unshare') {
        const key = /** @type {Element} */ (e.target).closest?.('[data-key]')?.getAttribute('data-key') ?? 'public';
        try {
          if (key === 'public') await sharePosts.unshare(rideId);
          else await shareCircles.unshare(key.slice(7), rideId);
          xf.dispatch('share:changed', rideId);
          xf.dispatch('ui:toast', t('share.takenBack'));
        } catch (err) {
          xf.dispatch('ui:toast', { text: err instanceof Error ? err.message : String(err), tone: 'warn', duration: 8000 });
        }
        return done();
      }
      const keys = chosen();
      if (!keys.length) return;
      if (okBtn) okBtn.disabled = true;
      try { localStorage.setItem(LAST_KEY, JSON.stringify(keys)); } catch { /* private mode */ }
      // photos go with the ride to the circles chosen, made small once
      const files = /** @type {HTMLInputElement | null} */ (form?.querySelector('input[name="photos"]'))?.files;
      const photos = files?.length ? await shrinkPhotos([...files]).catch(() => []) : [];
      /** @type {string[]} */
      const results = [];
      /** @type {string[]} */
      const failed = [];
      // one after the other: each circle's copy is sealed with its own key
      for (const key of keys) {
        try {
          const choice = choiceFor(key);
          results.push(await shareRide(rideId, choice.audience === 'circle' && photos.length ? { ...choice, photos } : choice, ride));
        } catch (err) {
          const name = audiences.find((a) => a.key === key)?.name ?? key;
          failed.push(`${name}: ${err instanceof Error ? err.message : String(err)}`);
        }
      }
      if (failed.length) xf.dispatch('ui:toast', { text: t('share.failedFor', { what: failed.join('; ') }), tone: 'warn', duration: 10000 });
      if (results.length) {
        xf.dispatch('share:changed', rideId);
        const one = results.every((r) => r === results[0]) ? results[0] : 'waiting';
        xf.dispatch('ui:toast', results.length > 1 && one === 'shared' ? t('share.result.sharedMany', { n: results.length }) : t(`share.result.${one}`));
      }
      done();
    };
    d.addEventListener('click', onClick);
    d.addEventListener('close', () => resolve(undefined), { once: true });
    if (typeof d.showModal === 'function') d.showModal(); else d.open = true;
  });
}

export { openShareDialog, sharesText, relevant };
