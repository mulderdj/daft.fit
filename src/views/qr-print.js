// @ts-check
import { fileHandler } from '../file.js';

/**
 * Prints an in-page QR sheet via @media print without opening popups or calling document.write.
 * @param {Element | null} qrEl
 * @param {string} [title]
 * @returns {boolean}
 */
function printQrElement(qrEl, title = '') {
    const svg = qrEl?.querySelector?.('.ch-qr__code svg');
    if(!svg || typeof document === 'undefined') return false;
    for(const old of document.querySelectorAll('.daft-print-qr')) old.remove();

    const sheet = document.createElement('div');
    sheet.className = 'daft-print-qr';
    sheet.setAttribute('aria-hidden', 'true');
    sheet.append(svg.cloneNode(true));
    const caption = String(title || qrEl?.querySelector?.('b')?.textContent || '').trim();
    if(caption) {
        const p = document.createElement('p');
        p.textContent = caption;
        sheet.append(p);
    }
    document.body.append(sheet);
    document.body.classList.add('is-printing-qr');

    let cleaned = false;
    const cleanup = () => {
        if(cleaned) return;
        cleaned = true;
        clearTimeout(fallbackTimer);
        window.removeEventListener('afterprint', cleanup);
        document.body.classList.remove('is-printing-qr');
        sheet.remove();
    };
    const fallbackTimer = setTimeout(cleanup, 60_000);
    /** @type {any} */ (fallbackTimer)?.unref?.();
    window.addEventListener('afterprint', cleanup, {once: true});

    try {
        window.print?.();
    } catch(err) {
        cleanup();
        throw err;
    }
    return true;
}

/** @param {string} title */
function slugFilename(title) {
    const base = String(title ?? '')
        .toLowerCase()
        .replace(/[^a-z0-9_-]+/g, '-')
        .replace(/^-+|-+$/g, '')
        .slice(0, 60);
    return `${base || 'daft-qr'}.svg`;
}

/**
 * Exports a QR card SVG file through fileHandler (browser download or Android Share Sheet).
 * @param {Element | null} qrEl
 * @param {string} [title]
 * @returns {Promise<boolean>}
 */
async function exportQrSvg(qrEl, title = '') {
    const svg = qrEl?.querySelector?.('.ch-qr__code svg');
    if(!svg) return false;
    const clone = /** @type {SVGElement} */ (svg.cloneNode(true));
    if(!clone.getAttribute('xmlns')) clone.setAttribute('xmlns', 'http://www.w3.org/2000/svg');
    const svgText = typeof XMLSerializer === 'function'
        ? new XMLSerializer().serializeToString(clone)
        : clone.outerHTML;
    const blob = new Blob([svgText], {type: 'image/svg+xml;charset=utf-8'});
    const caption = String(title || qrEl?.querySelector?.('b')?.textContent || '').trim();
    await fileHandler.save(blob, slugFilename(caption), 'image/svg+xml');
    return true;
}

export { printQrElement, exportQrSvg, slugFilename };
