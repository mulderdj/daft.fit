// @ts-check
//
// Shared locked / unavailable key-vault banner for Account & Backup, Circles,
// and Challenges. Uses the Material Symbols Rounded sprite (#icon-lock) and
// @daft/ui tokens with zero emojis.
//

import * as backendModule from '../daft-backend/index.js';
import { t } from '../i18n/index.js';
import { esc } from './training/format.js';

function currentVaultStatus() {
    const fn = /** @type {any} */ (backendModule).getVaultStatus;
    return typeof fn === 'function' ? fn() : 'ready';
}

/**
 * Renders an alert banner when the device key vault is locked or lacks a sealer; '' otherwise.
 * @param {{ showRecoverLink?: boolean }} [options]
 * @returns {string}
 */
function vaultBannerHtml({ showRecoverLink = true } = {}) {
    const state = currentVaultStatus();
    if (state !== 'locked' && state !== 'no-sealer') return '';
    const body = state === 'no-sealer' ? t('rider.vaultUnavailable') : t('rider.vaultLocked');
    const recoverBtn = showRecoverLink
        ? `<a class="btn rm--btn rm--quiet btn--quiet" href="#settings/account" data-vault-act="go-recover">${esc(t('rider.recoverAccount'))}</a>`
        : `<button type="button" class="btn rm--btn rm--quiet btn--quiet" data-vault-act="focus-recover">${esc(t('rider.recoverAccount'))}</button>`;
    return `<div class="rm--vault-banner" role="alert" data-vault-banner="${esc(state)}">
        <p class="rm--vault-head"><svg aria-hidden="true"><use href="#icon-lock"></use></svg><span>${esc(t('rider.vaultLockedTitle'))}</span></p>
        <p class="rm--note">${esc(body)}</p>
        <div class="cluster">
            <button type="button" class="btn rm--btn" data-vault-act="retry">${esc(t('rider.vaultRetry'))}</button>
            ${recoverBtn}
        </div>
    </div>`;
}

/**
 * Handles clicks on the vault banner's Retry / Recover buttons.
 * @param {Event} e
 * @param {{ onFocusRecover?: () => void }} [options]
 * @returns {Promise<boolean>} true if handled
 */
async function handleVaultBannerClick(e, { onFocusRecover } = {}) {
    const target = /** @type {Element | null} */ (e.target instanceof Element ? e.target.closest('[data-vault-act]') : null);
    if (!target) return false;
    const act = target.getAttribute('data-vault-act');
    if (act === 'retry') {
        const retry = /** @type {any} */ (backendModule).retryUnlockDaftIdentity;
        if (typeof retry === 'function') await retry().catch(() => {});
        return true;
    }
    if (act === 'focus-recover') {
        onFocusRecover?.();
        return true;
    }
    return false;
}

export { vaultBannerHtml, handleVaultBannerClick, currentVaultStatus };
