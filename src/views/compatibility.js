// @ts-check
//
// Why the trainer and sensors can't connect in this browser, and what to do.
// Bluetooth is missing for three different reasons, which need different
// advice: a page that isn't secure (plain http on another address; Chrome
// hides Bluetooth there), iOS (no Web Bluetooth in any browser), or a
// browser without it (Firefox, Safari).
//

import { t } from '../i18n/index.js';

function esc(s) {
    return String(s ?? '').replace(/[&<>"']/g, c => ({'&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;'}[c]));
}

// {secure, bluetooth, host, userAgent} -> {kind, text} | null
function compatibilityProblem({secure, bluetooth, host = '', userAgent = ''}) {
    if(bluetooth) return null;
    const name = String(host).replace(/:\d+$/, '');
    if(!secure) {
        return {
            kind: 'insecure',
            text: t('errors.compatInsecure', {host, name}),
        };
    }
    if(/iPhone|iPad|iPod/.test(userAgent)) {
        return {
            kind: 'ios',
            text: t('errors.compatIos'),
        };
    }
    return {
        kind: 'browser',
        text: t('errors.compatBrowser'),
    };
}

export { compatibilityProblem, esc };
