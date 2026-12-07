// @ts-check
//
// Words shared by <connected-computers>, <your-phone> and the notice about a
// change the phone's version replaced.
//

import { getLocale, t } from '../i18n/index.js';

/** the switches, in order; `read` is always on */
const SCOPES = Object.freeze([
  ['read', 'phoneSync.scopeRead'],
  ['write:rides', 'phoneSync.scopeRides'],
  ['write:plan', 'phoneSync.scopePlan'],
  ['write:wellness', 'phoneSync.scopeHealth'],
  ['share', 'phoneSync.scopeShare'],
]);

/** "5 minutes ago", "yesterday", in the rider's language @param {number} ms @param {number} [now] */
function when(ms, now = Date.now()) {
  const f = new Intl.RelativeTimeFormat(getLocale(), { numeric: 'auto' });
  const s = Math.max(0, Math.round((now - ms) / 1000));
  if (s < 60) return f.format(0, 'second');
  if (s < 3600) return f.format(-Math.round(s / 60), 'minute');
  if (s < 86_400) return f.format(-Math.round(s / 3600), 'hour');
  return f.format(-Math.round(s / 86_400), 'day');
}

const KINDS = ['rides', 'ratings', 'plan', 'workouts', 'wellness'];
/** @param {string} collection */
const kind = (collection) => t(`phoneSync.kind.${KINDS.includes(collection) ? collection : 'other'}`);

/** one or more @param {string} key @param {number} n */
const count = (key, n) => t(n === 1 ? `${key}One` : key, { n });

/** @param {import('../daft-backend/phone-queue.js').Notice} n */
function noticeText(n) {
  const what = [n.name ?? kind(n.collection), n.day].filter(Boolean).join(', ');
  return t(`phoneSync.notice.${n.kind}`, { what });
}

export { SCOPES, when, kind, count, noticeText };
