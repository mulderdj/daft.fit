// @ts-check
//
// <daft-panel>: Account, Sharing (Phase 9). What the rider shares and with
// whom: share settings, training circles, requests from paired computers (on
// the phone), what waits to be sent, the rider's own relays and Blossom
// servers, and the NIP-49 backup of their key. Pairing another device is
// <phone-connect> / <computer-connect> (the rider's key never leaves the phone).
//
// Nostr words (pubkey, relay, kind) stay out of the main lines; the servers
// and the key are at the end, for those who look for them.
//

import { xf } from '../functions.js';
import { daftBackend, sharing, sharePosts, shareCircles } from '../daft-backend/index.js';
import { circleInviteUrl, parseCircleInviteUrl } from '../daft-protocol/circles.js';
import { platform } from '../platform/index.js';
import { t, onLocaleChange } from '../i18n/index.js';

/** @param {unknown} s */
function esc(s) {
  return String(s ?? '').replace(/[&<>"']/g, (c) => /** @type {Record<string, string>} */ ({
    '&': '&amp;',
    '<': '&lt;',
    '>': '&gt;',
    '"': '&quot;',
    "'": '&#39;',
  })[c] ?? c);
}

const short = (/** @type {string} */ pk) => `${pk.slice(0, 8)}…${pk.slice(-4)}`;
const AUDIENCES = /** @type {const} */ (['private', 'circle', 'public']);
const SWITCHES = /** @type {const} */ ([['powerHr', 'share.catPowerHr'], ['gps', 'share.catGps']]);

class DaftPanel extends HTMLElement {
  connectedCallback() {
    this.abortController = new AbortController();
    const signal = { signal: this.abortController.signal };
    this._backupOutput = '';
    this._inviteOutput = '';
    this._flash = '';
    /** @type {any[]} */
    this._requests = [];

    this.addEventListener('click', (e) => this.onClick(e), signal);
    this.addEventListener('submit', (e) => this.onSubmit(e), signal);
    this.addEventListener('change', (e) => this.onChange(e), signal);
    xf.sub('share:requested', () => this.loadRequests(), signal);
    this._offLocale = onLocaleChange(() => this.render());
    this.render();
    this.loadRequests();
  }

  disconnectedCallback() {
    this.abortController?.abort();
    this._offLocale?.();
    this._offLocale = null;
  }

  async loadRequests() {
    if (!platform.android) return;
    const { shareRequests } = await import('../daft-backend/phone-service.js');
    this._requests = await shareRequests().catch(() => []);
    this.render();
  }

  /** @param {string} text */
  say(text) {
    this._flash = text;
    this.render();
  }

  /** @param {() => Promise<unknown>} fn @param {string} [done] */
  async run(fn, done) {
    try {
      await fn();
      if (done) this._flash = done;
    } catch (err) {
      this._flash = err instanceof Error ? err.message : String(err);
    }
    this.render();
  }

  /** @param {Event} e */
  onChange(e) {
    const el = /** @type {HTMLInputElement} */ (e.target);
    const sw = el.getAttribute('data-share-switch');
    if (sw) {
      const [audience, cat] = sw.split(':');
      const s = sharePosts.getSettings();
      sharePosts.setSettings({ ...s, categories: { ...s.categories, [audience]: { ...s.categories[/** @type {'circle' | 'public'} */ (audience)], [cat]: el.checked } } });
      this.render();
      return;
    }
    if (el.name === 'defaultAudience') {
      sharePosts.setSettings({ ...sharePosts.getSettings(), defaultAudience: el.value });
      this.render();
    }
  }

  /** @param {Event} e */
  async onClick(e) {
    const btn = /** @type {Element} */ (e.target).closest('[data-daft-act]');
    if (!btn) return;
    const act = btn.getAttribute('data-daft-act');
    const arg = btn.getAttribute('data-arg') ?? '';
    const [circle, who] = arg.split(':');

    switch (act) {
      case 'copy-pubkey': {
        const pk = daftBackend.identity.ensureIdentity().pubkey;
        await navigator.clipboard?.writeText(pk).catch(() => {});
        return this.say(t('rider.copiedPubkey'));
      }
      case 'remove-zone': {
        const s = sharePosts.getSettings();
        sharePosts.setSettings({ ...s, zones: s.zones.filter((_, i) => String(i) !== arg) });
        return this.render();
      }
      case 'circle-link': {
        this._inviteOutput = circleInviteUrl(shareCircles.inviteLink(circle));
        await navigator.clipboard?.writeText(this._inviteOutput).catch(() => {});
        return this.say(t('share.linkCopied'));
      }
      case 'circle-approve': return this.run(() => shareCircles.approve(circle, who), t('share.approved'));
      case 'circle-remove': return this.run(() => shareCircles.remove(circle, who), t('share.removed'));
      case 'circle-leave': return this.run(() => shareCircles.leave(circle), t('share.left'));
      case 'invite-accept': {
        const inv = shareCircles.invites().find((i) => i.circle === circle);
        return inv ? this.run(() => shareCircles.accept(inv), t('share.asked')) : undefined;
      }
      case 'invite-decline': shareCircles.decline(circle); return this.render();
      case 'circles-sync': return this.run(() => shareCircles.sync(), t('share.checked'));
      case 'outbox-send': return this.run(() => sharing.flush());
      case 'outbox-drop': sharing.outbox.drop(arg); return this.render();
      case 'request-share':
      case 'request-decline': {
        const req = this._requests.find((r) => r.id === arg);
        if (!req) return;
        const { dropShareRequest } = await import('../daft-backend/phone-service.js');
        if (act === 'request-share') {
          const { shareRide } = await import('./share-actions.js');
          await this.run(() => shareRide(req.rideId, { audience: req.audience, circle: req.circle, withFile: req.withFile }), t('share.result.shared'));
        }
        await dropShareRequest(arg);
        return this.loadRequests();
      }
    }
  }

  /** @param {Event} e */
  async onSubmit(e) {
    e.preventDefault();
    const form = /** @type {HTMLFormElement} */ (e.target);
    const kind = form.getAttribute('data-daft-form');
    const fd = new FormData(form);

    if (kind === 'endpoints') {
      const lines = (/** @type {string} */ name) => String(fd.get(name) || '')
        .split(/[\n,\s]+/)
        .map((s) => s.trim())
        .filter(Boolean);
      const { problems } = sharing.setEndpoints({
        relays: lines('relays'),
        blossom: lines('blossom'),
        onlyMyHosts: fd.get('onlyMyHosts') === 'on',
      });
      return this.say(problems.length
        ? t('rider.endpointsSkipped', { urls: problems.map((p) => p.url).join(', ') })
        : t('rider.savedEndpoints'));
    }

    if (kind === 'trim') {
      sharePosts.setSettings({ ...sharePosts.getSettings(), trimM: Number(fd.get('trimM')) });
      return this.say(t('share.saved'));
    }

    if (kind === 'zone') {
      const s = sharePosts.getSettings();
      const zone = { lat: Number(fd.get('lat')), lon: Number(fd.get('lon')), radiusM: Number(fd.get('radiusM')) || 500 };
      const next = sharePosts.setSettings({ ...s, zones: [...s.zones, zone] });
      return this.say(next.zones.length > s.zones.length ? t('share.zoneAdded') : t('share.zoneBad'));
    }

    if (kind === 'circle-new') {
      const name = String(fd.get('name') || '').trim();
      return this.run(() => shareCircles.create({ name, mutual: fd.get('mutual') === 'on' }), t('share.circleMade'));
    }

    if (kind === 'circle-join') {
      const inv = parseCircleInviteUrl(fd.get('link'));
      if (!inv) return this.say(t('share.linkBad'));
      return this.run(() => shareCircles.accept(inv), t('share.asked'));
    }

    if (kind === 'circle-invite') {
      const pk = String(fd.get('pubkey') || '').trim().toLowerCase();
      return this.run(() => shareCircles.invite(String(form.getAttribute('data-arg')), pk), t('share.invited'));
    }

    if (kind === 'backup-export') {
      try {
        const pw = String(fd.get('backupPassword') || '');
        this._backupOutput = daftBackend.identity.exportBackup(pw, 16);
        this._flash = t('rider.backupGenerated');
      } catch (err) {
        this._flash = err instanceof Error ? err.message : String(err);
      }
      this.render();
      return;
    }

    if (kind === 'backup-import') {
      try {
        const ncryptsec = String(fd.get('ncryptsec') || '').trim();
        const pw = String(fd.get('restorePassword') || '');
        const restored = daftBackend.identity.importBackup(ncryptsec, pw);
        this._flash = t('rider.restoredIdentity', { pubkey: restored.pubkey.slice(0, 12) });
      } catch (err) {
        this._flash = err instanceof Error ? err.message : String(err);
      }
      this.render();
    }
  }

  settingsHtml() {
    const s = sharePosts.getSettings();
    return `
        <h4 class="rm--h">${esc(t('share.whatTitle'))}</h4>
        <p class="rm--note">${esc(t('share.whatNote'))}</p>
        <fieldset class="rm--choices">
          <legend>${esc(t('share.defaultAudience'))}</legend>
          ${AUDIENCES.map((a) => `<label class="rm--check"><input type="radio" name="defaultAudience" value="${a}" ${s.defaultAudience === a ? 'checked' : ''}> <span>${esc(t(`share.audience.${a}`))}</span></label>`).join('')}
        </fieldset>
        <table class="rm--table">
          <thead><tr><th></th><th>${esc(t('share.audience.circle'))}</th><th>${esc(t('share.audience.public'))}</th></tr></thead>
          <tbody>
            <tr><td>${esc(t('share.catSummary'))}</td><td><input type="checkbox" checked disabled aria-label="${esc(t('share.catSummary'))}, ${esc(t('share.audience.circle'))}"></td><td><input type="checkbox" checked disabled aria-label="${esc(t('share.catSummary'))}, ${esc(t('share.audience.public'))}"></td></tr>
            ${SWITCHES.map(([cat, label]) => `<tr><td>${esc(t(label))}</td>${['circle', 'public'].map((a) => `
              <td><input type="checkbox" data-share-switch="${a}:${cat}" aria-label="${esc(t(label))}, ${esc(t(`share.audience.${a}`))}" ${s.categories[/** @type {'circle' | 'public'} */ (a)][cat] ? 'checked' : ''}></td>`).join('')}</tr>`).join('')}
          </tbody>
        </table>
        <form class="rm--form rm--inline" data-daft-form="trim">
          <label class="field">${esc(t('share.trimLabel'))}
            <input class="input" name="trimM" type="number" min="0" max="2000" step="50" value="${s.trimM}">
          </label>
          <button type="submit" class="btn rm--btn">${esc(t('share.save'))}</button>
        </form>
        <p class="rm--note">${esc(t('share.zonesNote'))}</p>
        <ul class="rm--list">
          ${s.zones.map((z, i) => `<li>${z.lat.toFixed(4)}, ${z.lon.toFixed(4)} · ${z.radiusM} m
            <button type="button" class="btn rm--btn rm--quiet btn--quiet" data-daft-act="remove-zone" data-arg="${i}">${esc(t('share.remove'))}</button></li>`).join('')}
        </ul>
        <form class="rm--form rm--inline" data-daft-form="zone">
          <input class="input" name="lat" type="number" step="any" min="-90" max="90" placeholder="${esc(t('share.lat'))}" required>
          <input class="input" name="lon" type="number" step="any" min="-180" max="180" placeholder="${esc(t('share.lon'))}" required>
          <input class="input" name="radiusM" type="number" min="100" max="5000" step="50" value="500" aria-label="${esc(t('share.radius'))}">
          <button type="submit" class="btn rm--btn">${esc(t('share.addZone'))}</button>
        </form>`;
  }

  circlesHtml() {
    const me = daftBackend.identity.publicKey();
    const circles = shareCircles.list().filter((c) => c.status !== 'left');
    const invites = shareCircles.invites();
    const circle = (/** @type {any} */ c) => {
      const members = c.members.filter((/** @type {any} */ m) => m.status === 'member');
      const pending = c.members.filter((/** @type {any} */ m) => m.status === 'pending');
      const owner = c.role === 'owner';
      return `<li class="rm--circle">
        <b>${esc(c.name)}</b> · ${esc(t(`share.circleStatus.${c.status}`))} · ${esc(t('share.members', { n: members.length }))}
        ${owner ? `<button type="button" class="btn rm--btn rm--quiet btn--quiet" data-daft-act="circle-link" data-arg="${esc(c.id)}">${esc(t('share.copyLink'))}</button>` : ''}
        ${!owner && c.status !== 'removed' ? `<button type="button" class="btn rm--btn rm--quiet btn--quiet" data-daft-act="circle-leave" data-arg="${esc(c.id)}">${esc(t('share.leave'))}</button>` : ''}
        ${owner && pending.length ? `<ul>${pending.map((/** @type {any} */ m) => `<li>${esc(t('share.waiting', { who: short(m.pubkey) }))}
          <button type="button" class="btn rm--btn" data-daft-act="circle-approve" data-arg="${esc(c.id)}:${esc(m.pubkey)}">${esc(t('share.approve'))}</button>
          <button type="button" class="btn rm--btn rm--quiet btn--quiet" data-daft-act="circle-remove" data-arg="${esc(c.id)}:${esc(m.pubkey)}">${esc(t('share.decline'))}</button></li>`).join('')}</ul>` : ''}
        ${owner ? `<ul>${members.filter((/** @type {any} */ m) => m.pubkey !== me).map((/** @type {any} */ m) => `<li>${esc(short(m.pubkey))}
          <button type="button" class="btn rm--btn rm--quiet btn--quiet" data-daft-act="circle-remove" data-arg="${esc(c.id)}:${esc(m.pubkey)}">${esc(t('share.remove'))}</button></li>`).join('')}</ul>
          <form class="rm--form rm--inline" data-daft-form="circle-invite" data-arg="${esc(c.id)}">
            <input class="input" name="pubkey" placeholder="${esc(t('share.inviteKey'))}" pattern="[0-9a-fA-F]{64}" required>
            <button type="submit" class="btn rm--btn">${esc(t('share.invite'))}</button>
          </form>` : ''}
      </li>`;
    };
    return `
        <h4 class="rm--h">${esc(t('share.circlesTitle'))}</h4>
        ${invites.length ? `<ul class="rm--list">${invites.map((i) => `<li>${esc(t('share.invitedTo', { name: i.name || short(i.circle) }))}
          <button type="button" class="btn rm--btn" data-daft-act="invite-accept" data-arg="${esc(i.circle)}">${esc(t('share.join'))}</button>
          <button type="button" class="btn rm--btn rm--quiet btn--quiet" data-daft-act="invite-decline" data-arg="${esc(i.circle)}">${esc(t('share.decline'))}</button></li>`).join('')}</ul>` : ''}
        <ul class="rm--list">${circles.map(circle).join('')}</ul>
        ${this._inviteOutput ? `<input class="input" readonly value="${esc(this._inviteOutput)}" aria-label="${esc(t('share.copyLink'))}">` : ''}
        <form class="rm--form rm--inline" data-daft-form="circle-new">
          <input class="input" name="name" maxlength="60" placeholder="${esc(t('share.circleName'))}" required>
          <label class="rm--check"><input type="checkbox" name="mutual" checked> <span>${esc(t('share.mutual'))}</span></label>
          <button type="submit" class="btn rm--btn">${esc(t('share.newCircle'))}</button>
        </form>
        <form class="rm--form rm--inline" data-daft-form="circle-join">
          <input class="input" name="link" placeholder="daftfit://circle?…" required aria-label="${esc(t('share.joinLink'))}">
          <button type="submit" class="btn rm--btn">${esc(t('share.join'))}</button>
        </form>
        <button type="button" class="btn rm--btn rm--quiet btn--quiet" data-daft-act="circles-sync">${esc(t('share.check'))}</button>`;
  }

  requestsHtml() {
    if (!this._requests.length) return '';
    const circleName = (/** @type {string} */ id) => shareCircles.get(id)?.name ?? short(id);
    return `
        <h4 class="rm--h">${esc(t('share.requestsTitle'))}</h4>
        <ul class="rm--list">${this._requests.map((r) => `<li>
          ${esc(t('share.requestLine', { to: r.audience === 'public' ? t('share.audience.public') : circleName(r.circle) }))}
          <button type="button" class="btn rm--btn" data-daft-act="request-share" data-arg="${esc(r.id)}">${esc(t('share.shareBtn'))}</button>
          <button type="button" class="btn rm--btn rm--quiet btn--quiet" data-daft-act="request-decline" data-arg="${esc(r.id)}">${esc(t('share.decline'))}</button>
        </li>`).join('')}</ul>`;
  }

  outboxHtml() {
    const waiting = sharing.outbox.list();
    if (!waiting.length) return '';
    return `
        <p class="rm--note" role="status">${esc(t('share.outbox', { n: waiting.length }))}
          <button type="button" class="btn rm--btn rm--quiet btn--quiet" data-daft-act="outbox-send">${esc(t('share.sendNow'))}</button></p>
        <ul class="rm--list">${waiting.filter((w) => w.lastError).map((w) => `<li>${esc(w.lastError)}
          <button type="button" class="btn rm--btn rm--quiet btn--quiet" data-daft-act="outbox-drop" data-arg="${esc(w.event.id)}">${esc(t('share.remove'))}</button></li>`).join('')}</ul>`;
  }

  render() {
    const id = daftBackend.identity.ensureIdentity();
    const ep = sharing.getEndpoints();

    this.innerHTML = `
      <div class="daft-box">
        ${this._flash ? `<p class="rm--note" role="status"><b>${esc(this._flash)}</b></p>` : ''}
        ${this.requestsHtml()}
        ${this.outboxHtml()}
        ${this.settingsHtml()}
        ${this.circlesHtml()}

        <h4 class="rm--h">${esc(t('rider.relaysBlossom'))}</h4>
        <form class="rm--form" data-daft-form="endpoints">
          <label class="field">${esc(t('rider.nostrRelaysLabel'))}
            <textarea class="input" name="relays" rows="2">${esc(ep.relays.join('\n'))}</textarea>
          </label>
          <label class="field">${esc(t('rider.blossomServersLabel'))}
            <textarea class="input" name="blossom" rows="2">${esc(ep.blossom.join('\n'))}</textarea>
          </label>
          <label class="rm--check">
            <input type="checkbox" name="onlyMyHosts" ${ep.onlyMyHosts ? 'checked' : ''}>
            <span>${esc(t('rider.onlyMyHosts'))}</span>
          </label>
          <div class="rm--buttons">
            <button type="submit" class="btn rm--btn">${esc(t('rider.saveEndpoints'))}</button>
          </div>
        </form>

        <p class="rm--note">
          ${esc(t('rider.daftPubkey'))} <code>${esc(id.pubkey.slice(0, 16))}…${esc(id.pubkey.slice(-8))}</code>
          <button type="button" class="btn rm--btn rm--quiet btn--quiet" data-daft-act="copy-pubkey">${esc(t('rider.copyFullHex'))}</button>
        </p>

        <h4 class="rm--h">${esc(t('rider.backupRecoverTitle'))}</h4>
        <p class="rm--note">${esc(t('rider.backupRecoverNote'))}</p>
        <form class="rm--form rm--inline" data-daft-form="backup-export">
          <input class="input" name="backupPassword" type="password" minlength="8" placeholder="${esc(t('rider.backupPassphrasePlaceholder'))}" required>
          <button type="submit" class="btn rm--btn">${esc(t('rider.backupBtn'))}</button>
        </form>
        ${this._backupOutput ? `<textarea class="input" rows="2" readonly style="margin-top:0.4rem;">${esc(this._backupOutput)}</textarea>` : ''}
        <form class="rm--form" data-daft-form="backup-import" style="margin-top:0.5rem;">
          <input class="input" name="ncryptsec" placeholder="ncryptsec1..." required>
          <input class="input" name="restorePassword" type="password" placeholder="${esc(t('rider.passphrase'))}" required>
          <button type="submit" class="btn rm--btn">${esc(t('rider.recoverAccount'))}</button>
        </form>
      </div>
    `;
  }
}

if (!customElements.get('daft-panel')) {
  customElements.define('daft-panel', DaftPanel);
}

export { DaftPanel };
