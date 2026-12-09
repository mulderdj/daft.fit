// @ts-check
//
// The Share dialog of a ride (Phase 9): who sees it (Public or one of the
// rider's circles), whether its file goes along, and in plain words what that
// shares, before anything leaves. Settings, circles and servers are in
// Account, Sharing.
//

import { t } from '../i18n/index.js';
import { xf } from '../functions.js';
import { shareRide, isPhoneRide, loadRide, canAskPhone } from './share-actions.js';
import { redactForShare } from '../daft-protocol/share-privacy.js';

/** what can be switched for one ride; notes go to circles only */
const ONE_RIDE = /** @type {const} */ ([['power', 'share.catPower'], ['hr', 'share.catHr'], ['load', 'share.catLoad'], ['gps', 'share.catGps'], ['notes', 'share.catNotes']]);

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
  if (r.summary.notes) parts.push(t('share.partNotes'));
  if (r.hasRoute) parts.push(t('share.partRoute'));
  if (withFile && r.samples.length) parts.push(t('share.partFile'));
  return t('share.shares', { what: parts.join(', ') });
}

/**
 * Opens the dialog for one ride. Resolves once it closes.
 * @param {string} rideId
 */
async function openShareDialog(rideId) {
  if (typeof document === 'undefined') return;
  const { sharing, sharePosts, shareCircles } = await import('../daft-backend/index.js');
  const { rideToShare } = await import('../daft-backend/share-posts.js');
  const phone = await isPhoneRide(rideId);
  if (phone && !(await canAskPhone())) {
    xf.dispatch('ui:toast', { text: t('share.phoneNoScope'), tone: 'warn', duration: 8000 });
    return;
  }
  const ride = phone ? null : await loadRide(rideId);
  const servers = sharing.getEndpoints();
  const circles = shareCircles.list().filter((c) => c.status === 'active');
  const shared = sharePosts.posts().some((p) => p.rideId === rideId);

  /** @type {HTMLDialogElement | null} */
  let dlg = document.querySelector('#dialog--share');
  if (!dlg) {
    dlg = document.createElement('dialog');
    dlg.id = 'dialog--share';
    dlg.className = 'dialog confirm-dialog';
    dlg.setAttribute('aria-labelledby', 'share-dialog-title');
    document.body.append(dlg);
  }
  const d = dlg;
  const noServers = !phone && servers.relays.length === 0;
  d.innerHTML = `
    <h2 id="share-dialog-title" class="card__title">${esc(t('share.title'))}</h2>
    ${noServers ? `<p class="confirm-dialog__msg">${esc(t('share.noRelays'))}</p>` : `
    <form method="dialog" class="rm--form" data-share-form>
      <fieldset class="rm--choices">
        <legend>${esc(t('share.who'))}</legend>
        <label class="rm--check"><input type="radio" name="to" value="public" checked> <span>${esc(t('share.public'))}</span></label>
        ${circles.map((c) => `<label class="rm--check"><input type="radio" name="to" value="circle:${esc(c.id)}"> <span>${esc(c.name)}</span></label>`).join('')}
      </fieldset>
      ${phone ? '' : `<fieldset class="rm--choices" data-share-cats>
        <legend>${esc(t('share.thisRide'))}</legend>
        ${ONE_RIDE.map(([cat, label]) => `<label class="rm--check" data-cat-row="${cat}"><input type="checkbox" name="cat" value="${cat}"> <span>${esc(t(label))}</span></label>`).join('')}
      </fieldset>`}
      <label class="rm--check">
        <input type="checkbox" name="withFile"> <span>${esc(t('share.withFile'))}</span>
      </label>
      <p class="rm--note" data-share-what role="status"></p>
      <p class="rm--note">${esc(phone ? t('share.viaPhone') : t('share.copiesNote'))}</p>
    </form>`}
    <div class="confirm-dialog__actions">
      ${shared && !phone ? `<button type="button" class="btn btn--secondary" data-share="unshare">${esc(t('share.takeBack'))}</button>` : ''}
      <button type="button" class="btn btn--secondary" data-share="cancel">${esc(t('common.cancel'))}</button>
      ${noServers ? '' : `<button type="button" class="btn btn--primary" data-share="ok">${esc(phone ? t('share.askPhone') : t('share.shareBtn'))}</button>`}
    </div>`;

  const form = /** @type {HTMLFormElement | null} */ (d.querySelector('[data-share-form]'));
  const cats = () => (form ? /** @type {HTMLInputElement[]} */ ([...form.querySelectorAll('input[name="cat"]')]) : []);
  const choice = () => {
    const fd = new FormData(/** @type {HTMLFormElement} */ (form));
    const to = String(fd.get('to') ?? 'public');
    // phone rides: the phone uses the circle's own switches
    const categories = phone ? undefined : Object.fromEntries(cats().filter((i) => !i.disabled).map((i) => [i.value, i.checked]));
    return to.startsWith('circle:')
      ? { audience: /** @type {const} */ ('circle'), circle: to.slice(7), withFile: fd.get('withFile') === 'on', categories }
      : { audience: /** @type {const} */ ('public'), withFile: fd.get('withFile') === 'on', categories };
  };
  // who sees it chosen: the switches as that circle (or Public) has them
  const fill = () => {
    if (!form) return;
    const c = choice();
    const now = c.circle ? shareCircles.categoriesOf(c.circle) : sharePosts.getSettings().categories.public;
    for (const i of cats()) {
      const off = c.audience === 'public' && i.value === 'notes';
      i.disabled = off;
      i.checked = !off && now[/** @type {keyof typeof now} */ (i.value)];
      /** @type {HTMLElement} */ (i.closest('label')).hidden = off || (i.value === 'notes' && !ride?.summary?.notes);
    }
    // a ride without its file on this device (an imported .fit) has nothing to attach
    const file = /** @type {HTMLInputElement} */ (form.querySelector('input[name="withFile"]'));
    file.disabled = !phone && !ride?.samples?.length;
    file.checked = !file.disabled && !!now.file;
  };
  const describe = () => {
    const what = d.querySelector('[data-share-what]');
    if (!what || !form) return;
    if (!ride) { what.textContent = ''; return; }
    const c = choice();
    const s = sharePosts.getSettings();
    const base = c.circle ? shareCircles.categoriesOf(c.circle) : s.categories.public;
    const settings = { ...s, categories: { ...s.categories, [c.audience]: { ...base, ...c.categories } } };
    const r = redactForShare(rideToShare(ride.summary), ride.samples, c.audience, settings);
    what.textContent = sharesText(r, c.withFile);
  };
  form?.addEventListener('change', (e) => {
    if (/** @type {HTMLInputElement} */ (e.target).name === 'to') fill();
    describe();
  });
  fill();
  describe();

  return new Promise((resolve) => {
    const done = () => { d.removeEventListener('click', onClick); if (d.open) d.close(); resolve(undefined); };
    const onClick = async (/** @type {Event} */ e) => {
      const act = /** @type {Element} */ (e.target).closest?.('[data-share]')?.getAttribute('data-share');
      if (!act) return;
      if (act === 'cancel') return done();
      try {
        if (act === 'unshare') {
          await sharePosts.unshare(rideId);
          xf.dispatch('ui:toast', t('share.takenBack'));
        } else {
          const result = await shareRide(rideId, choice(), ride);
          xf.dispatch('ui:toast', t(`share.result.${result}`));
        }
      } catch (err) {
        xf.dispatch('ui:toast', { text: err instanceof Error ? err.message : String(err), tone: 'warn', duration: 8000 });
      }
      done();
    };
    d.addEventListener('click', onClick);
    d.addEventListener('close', () => resolve(undefined), { once: true });
    if (typeof d.showModal === 'function') d.showModal(); else d.open = true;
  });
}

export { openShareDialog, sharesText };
