// @ts-check
//
// The words on the "Connect to your phone" screens (phone-connect.js), kept
// apart so every error code is sure to have its explanation. Plain language:
// what happened, what to do next. No technical terms.
//

import { t } from '../i18n/index.js';

/** @typedef {{title: string, detail: string, retry: string, back: boolean}} ErrorCopy */

/**
 * One failure's words, read in the rider's language each time they are shown.
 * `back` (not enumerable) says the button goes back rather than trying again.
 * @param {string} prefix @param {string} retry
 * @returns {ErrorCopy}
 */
function errorEntry(prefix, retry) {
  const entry = {
    get title() { return t(`${prefix}.title`); },
    get detail() { return t(`${prefix}.detail`); },
    get retry() { return t(`pc.retry.${retry}`); },
  };
  Object.defineProperty(entry, 'back', { value: retry === 'back' });
  return /** @type {ErrorCopy} */ (Object.freeze(entry));
}

/** @param {string} prefix @param {Record<string, string>} retries code -> pc.retry.<key> */
const errorTable = (prefix, retries) => Object.freeze(Object.fromEntries(
  Object.entries(retries).map(([code, retry]) => [code, errorEntry(`${prefix}${code}`, retry)])));

/** words looked up by name, in the rider's language @param {string} prefix @param {string[]} names */
const copyTable = (prefix, names) => Object.freeze(Object.defineProperties({},
  Object.fromEntries(names.map((name) => [name, { get: () => t(`${prefix}${name}`), enumerable: true }]))));

/** @type {Readonly<Record<string, ErrorCopy>>} */
const ERROR_COPY = errorTable('pc.err.', {'expired': 'again', 'used': 'again', 'proof-rejected': 'again', 'tampered': 'again', 'out-of-order': 'again', 'not-allowed': 'again', 'revoked': 'connectAgain', 'other-rider': 'again', 'busy': 'again', 'unsupported-version': 'startOver', 'bad-link': 'startOver', 'not-a-pairing-link': 'startOver', 'bad-message': 'again', 'closed': 'again', 'unreachable': 'again', 'pin-mismatch': 'again', 'unavailable': 'back', 'unknown': 'again'});

/** The explanation for a failure code; unknown codes get the general one. @param {string | undefined} code */
function errorCopy(code) {
  return ERROR_COPY[String(code)] ?? ERROR_COPY.unknown;
}

/** @type {Readonly<Record<string, string>>} */
const COPY = copyTable('pc.', ['heading', 'intro', 'scan', 'paste', 'pastePlaceholder', 'pasteContinue', 'pasteHelp', 'scanHelp', 'noCamera', 'cameraBlocked', 'cancel', 'confirmHeading', 'phoneId', 'address', 'access', 'connect', 'connecting', 'codeHeading', 'codeHelp', 'codeMismatch', 'copying', 'copyingFiles', 'stopFiles', 'doneHeading', 'close', 'phonesHeading', 'forget', 'refreshHelp']);

// --- the phone's side: "Connect a computer" (computer-connect.js) ---

/** @type {Readonly<Record<string, ErrorCopy>>} */
const HOST_ERROR_COPY = errorTable('pch.err.', {'no-network': 'again', 'local-network-denied': 'again', 'local-network-undeclared': 'back', 'expired': 'newCode', 'closed': 'newCode', 'proof-rejected': 'newCode', 'bad-message': 'again', 'unavailable': 'back', 'unknown': 'again'});

/** @param {string | undefined} code */
function hostErrorCopy(code) {
  return HOST_ERROR_COPY[String(code)] ?? HOST_ERROR_COPY.unknown;
}

/** @type {Readonly<Record<string, string>>} */
const HOST_COPY = copyTable('pch.', ['heading', 'intro', 'show', 'starting', 'scanHelp', 'copyLink', 'copied', 'keepOpen', 'confirmMatch', 'allow', 'dontAllow', 'sending', 'doneHeading', 'close', 'denied', 'cancel']);

/** "3 rides", "1 workout" @param {'ride' | 'workout' | 'plan'} kind @param {number} n */
const counted = (kind, n) => t(`pc.n.${kind}.${n === 1 ? 'one' : 'many'}`, { n });

/** "1 ride, 2 workouts and 1 planned session" @param {string[]} parts */
const listed = (parts) => (parts.length > 1 ? t('pc.and', { list: parts.slice(0, -1).join(', '), last: parts.at(-1) }) : parts[0]);

/** "Allow daft.fit on Linux to see your rides?" @param {string} deviceName */
function allowQuestion(deviceName) {
  return t('pc.allowQ', { name: deviceName || t('pc.thisComputer') });
}

/** "Sent 12 rides and 3 workouts to daft.fit on Linux." @param {Record<string, number>} counts @param {string} [deviceName] */
function sentSummary(counts = {}, deviceName = '') {
  const parts = [];
  if (counts.rides) parts.push(counted('ride', counts.rides));
  if (counts.workouts) parts.push(counted('workout', counts.workouts));
  if (counts.plan) parts.push(counted('plan', counts.plan));
  if (!parts.length) return t('pc.sentNothing');
  return deviceName ? t('pc.sentTo', { list: listed(parts), name: deviceName }) : t('pc.sent', { list: listed(parts) });
}

/** "about 3 minutes", "less than a minute" @param {number} seconds */
function timeLeft(seconds) {
  if (seconds < 60) return t('pc.time.lessMinute');
  const m = Math.round(seconds / 60);
  return m === 1 ? t('pc.time.aboutMinute') : t('pc.time.aboutMinutes', { n: m });
}

/** "123 456" @param {string} code */
function spacedCode(code) {
  return /^\d{6}$/.test(code) ? `${code.slice(0, 3)} ${code.slice(3)}` : code;
}

/** "Copied 3 rides and 1 workout." from the sync's changed counts @param {Record<string, {upserted: string[]}>} changed */
function copiedSummary(changed = {}) {
  /** @param {string} k */
  const n = (k) => changed[k]?.upserted?.length ?? 0;
  const parts = [];
  if (n('rides')) parts.push(counted('ride', n('rides')));
  if (n('workouts')) parts.push(counted('workout', n('workouts')));
  if (n('plan')) parts.push(counted('plan', n('plan')));
  if (!parts.length) return t('pc.upToDate');
  return t('pc.copied', { list: listed(parts) });
}

/** "Copying ride files: 3 of 12…" @param {number} done @param {number} total */
function filesProgress(done, total) {
  return total > 0 ? t('pc.files.progress', { n: Math.min(done + 1, total), total }) : COPY.copyingFiles;
}

/**
 * What happened to the rides' files, in plain words; '' when there was
 * nothing to copy. Rides whose file couldn't come are said apart: too large,
 * not on the phone, or not this time.
 * @param {{fetched: string[], failed: Array<{ride: string, code: string}>} | null | undefined} files
 */
function filesSummary(files) {
  if (!files) return '';
  /** @param {string} key @param {number} n */
  const say = (key, n) => t(`pc.files.${key}.${n === 1 ? 'one' : 'many'}`, { n });
  const failed = files.failed ?? [];
  const count = (/** @type {string[]} */ codes) => failed.filter((f) => codes.includes(f.code)).length;
  const tooLarge = count(['too-large']);
  const notOnPhone = count(['not-found']);
  const other = failed.length - tooLarge - notOnPhone;
  const parts = [];
  if (files.fetched?.length) parts.push(say('fetched', files.fetched.length));
  if (notOnPhone) parts.push(say('notOnPhone', notOnPhone));
  if (tooLarge) parts.push(say('tooLarge', tooLarge));
  if (other) parts.push(say('other', other));
  return parts.join(' ');
}

/**
 * Adds up what a copy in several parts changed.
 * @param {Record<string, {upserted: string[]}> | null | undefined} total
 * @param {Record<string, {upserted: string[]}> | undefined} part
 */
function mergeChanged(total, part = {}) {
  /** @type {Record<string, {upserted: string[]}>} */
  const out = {};
  for (const src of [total ?? {}, part]) {
    for (const [k, v] of Object.entries(src)) out[k] = { upserted: [...(out[k]?.upserted ?? []), ...(v?.upserted ?? [])] };
  }
  return out;
}

/** "5 minutes ago", "just now" @param {number | undefined} ms @param {number} [now] */
function ago(ms, now = Date.now()) {
  if (!ms) return t('pc.ago.notYet');
  const s = Math.max(0, Math.round((now - ms) / 1000));
  if (s < 60) return t('pc.ago.justNow');
  const m = Math.round(s / 60);
  if (m < 60) return m === 1 ? t('pc.ago.minute') : t('pc.ago.minutes', { n: m });
  const h = Math.round(m / 60);
  if (h < 24) return h === 1 ? t('pc.ago.hour') : t('pc.ago.hours', { n: h });
  const d = Math.round(h / 24);
  return d === 1 ? t('pc.ago.yesterday') : t('pc.ago.days', { n: d });
}

export { ERROR_COPY, COPY, errorCopy, timeLeft, spacedCode, copiedSummary, filesProgress, filesSummary, mergeChanged, ago,
  HOST_ERROR_COPY, HOST_COPY, hostErrorCopy, allowQuestion, sentSummary };
