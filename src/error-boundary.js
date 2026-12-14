// @ts-check
//
// Global error boundary (LOW-01): surfaces unexpected runtime errors and
// unhandled promise rejections through a rate-limited user-visible toast
// without exposing raw stack traces or sensitive values, plus a boot failure
// alert banner if shell initialization fails before views mount.
//

const SECRET_RE = /\b(nsec1|ncryptsec1)[0-9a-z]+\b/gi;

/** @param {unknown} err */
function safeSummary(err) {
  const raw = err instanceof Error ? `${err.name}: ${err.message}` : String(err ?? 'Unknown error');
  return raw.replace(SECRET_RE, '[redacted]').slice(0, 180);
}

/**
 * Installs rate-limited global `error` and `unhandledrejection` handlers.
 * @param {{
 *   win?: Pick<Window, 'addEventListener' | 'removeEventListener'>,
 *   xf: { dispatch: (event: string, data?: any) => void },
 *   t: (key: string) => string,
 *   minIntervalMs?: number,
 *   now?: () => number,
 * }} opts
 * @returns {() => void}
 */
export function installErrorBoundary({ win = globalThis, xf, t, minIntervalMs = 10_000, now = Date.now }) {
  if (!win || typeof win.addEventListener !== 'function') return () => {};
  let lastToastAt = -Infinity;

  const notify = (/** @type {unknown} */ err) => {
    console.error(':error-boundary', safeSummary(err));
    const at = now();
    if (at - lastToastAt < minIntervalMs) return;
    lastToastAt = at;
    xf?.dispatch('ui:toast', { text: t('error.unexpected'), tone: 'warn', duration: 4000 });
  };

  /** @param {ErrorEvent} ev */
  const onError = (ev) => notify(ev?.error ?? ev?.message);
  /** @param {PromiseRejectionEvent} ev */
  const onRejection = (ev) => notify(ev?.reason);

  win.addEventListener('error', onError);
  win.addEventListener('unhandledrejection', onRejection);
  return () => {
    win.removeEventListener?.('error', onError);
    win.removeEventListener?.('unhandledrejection', onRejection);
  };
}

/**
 * Displays an accessible alert banner if app boot fails before views mount.
 * @param {Document | null | undefined} doc
 * @param {string} message
 */
export function showBootErrorBanner(doc, message) {
  const body = doc?.body;
  if (!doc || !body) return null;
  for (const prev of doc.querySelectorAll('[data-boot-error]')) prev.remove();
  const banner = doc.createElement('div');
  banner.className = 'app-boot-error';
  banner.setAttribute('role', 'alert');
  banner.setAttribute('data-boot-error', '');
  banner.textContent = String(message ?? '');
  body.prepend(banner);
  return banner;
}
