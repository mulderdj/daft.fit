// @ts-check
//
// The words on the "Connect to your phone" screens (phone-connect.js), kept
// apart so every error code is sure to have its explanation. Plain language:
// what happened, what to do next. No technical terms.
//

/** @typedef {{title: string, detail: string, retry: string}} ErrorCopy */

/** @type {Readonly<Record<string, ErrorCopy>>} */
const ERROR_COPY = Object.freeze({
  'expired': {
    title: 'This code has run out',
    detail: 'A code works for a few minutes. Show a new code on your phone and try again.',
    retry: 'Try again',
  },
  'used': {
    title: 'This code was already used',
    detail: 'Each code works once. Show a new code on your phone and try again.',
    retry: 'Try again',
  },
  'proof-rejected': {
    title: 'Your phone didn\'t accept this computer',
    detail: 'The code may not have been read completely. Show a new code on your phone and scan it again.',
    retry: 'Try again',
  },
  'tampered': {
    title: 'The connection was interrupted',
    detail: 'Something changed the data on its way between your phone and this computer, so it was stopped. Nothing was copied. Use your own Wi-Fi or your phone\'s hotspot, then try again.',
    retry: 'Try again',
  },
  'out-of-order': {
    title: 'The connection got mixed up',
    detail: 'Some data went missing or arrived twice, so it was stopped. Try again with a new code.',
    retry: 'Try again',
  },
  'not-allowed': {
    title: 'Your phone didn\'t allow this computer',
    detail: 'If that was a mistake, show a new code on your phone and tap Allow this time.',
    retry: 'Try again',
  },
  'revoked': {
    title: 'Your phone took this computer\'s access away',
    detail: 'To connect it again, show a new code on your phone.',
    retry: 'Connect again',
  },
  'other-rider': {
    title: 'Your phone is on another rider',
    detail: 'Switch to your own name in DAFT.fit on your phone, then try again.',
    retry: 'Try again',
  },
  'busy': {
    title: 'Your phone is busy with another computer',
    detail: 'Wait a minute, then try again.',
    retry: 'Try again',
  },
  'unsupported-version': {
    title: 'This code is from another version of daft.fit',
    detail: 'Update daft.fit on your phone and on this computer, then show a new code.',
    retry: 'Start over',
  },
  'bad-link': {
    title: 'That link isn\'t complete',
    detail: 'Copy the whole link from your phone, or scan the code instead.',
    retry: 'Start over',
  },
  'not-a-pairing-link': {
    title: 'That isn\'t a daft.fit link',
    detail: 'Copy the link from the screen on your phone that shows the code.',
    retry: 'Start over',
  },
  'bad-message': {
    title: 'Your phone sent something this computer doesn\'t understand',
    detail: 'Update daft.fit on your phone and on this computer, then try again.',
    retry: 'Try again',
  },
  'closed': {
    title: 'The connection to your phone ended',
    detail: 'Keep daft.fit open on your phone with the code showing, then try again.',
    retry: 'Try again',
  },
  'unreachable': {
    title: 'Can\'t reach your phone',
    detail: 'Put your phone and this computer on the same Wi-Fi, or connect this computer to your phone\'s hotspot. Keep the code showing on your phone. If a VPN (such as Proton VPN) is on in your phone, pause it or let it allow local network access, then try again.',
    retry: 'Try again',
  },
  'pin-mismatch': {
    title: 'That wasn\'t your phone',
    detail: 'Something answered at your phone\'s address, but it isn\'t the phone that showed the code. Nothing was shared. Show a new code on your phone and try again.',
    retry: 'Try again',
  },
  'unavailable': {
    title: 'Use the daft.fit desktop app for this',
    detail: 'Connecting to your phone works in the daft.fit app for Windows and Linux. It doesn\'t work in a web browser yet.',
    retry: 'Back',
  },
  'unknown': {
    title: 'Something went wrong',
    detail: 'Try again with a new code from your phone.',
    retry: 'Try again',
  },
});

/** The explanation for a failure code; unknown codes get the general one. @param {string | undefined} code */
function errorCopy(code) {
  return ERROR_COPY[String(code)] ?? ERROR_COPY.unknown;
}

const COPY = Object.freeze({
  heading: 'Connect to your phone',
  intro: 'See the rides and workouts from your phone on this computer. At first it can only look at them. On your phone you choose what else it may do.',
  scan: 'Scan the code',
  paste: 'Paste link',
  pastePlaceholder: 'daftfit://pair?…',
  pasteContinue: 'Continue',
  pasteHelp: 'On your phone, open the screen that shows the code and copy its link.',
  scanHelp: 'Point your camera at the code on your phone.',
  noCamera: 'This computer has no camera daft.fit can use. Paste the link instead.',
  cameraBlocked: 'daft.fit isn\'t allowed to use the camera. Paste the link instead.',
  cancel: 'Cancel',
  confirmHeading: 'Connect to this phone?',
  phoneId: 'Phone ID',
  address: 'Address',
  access: 'This computer will be able to see your rides and workouts. It can\'t change them unless you turn that on later, on your phone.',
  connect: 'Connect',
  connecting: 'Connecting to your phone…',
  codeHeading: 'Check the numbers',
  codeHelp: 'Your phone shows the same numbers. If they match, tap Allow on your phone.',
  codeMismatch: 'If they don\'t match, tap Don\'t allow on your phone.',
  copying: 'Allowed. Copying your rides…',
  copyingFiles: 'Copying ride files…',
  stopFiles: 'Stop copying files',
  doneHeading: 'Connected',
  close: 'Done',
  phonesHeading: 'Other phones on this computer',
  forget: 'Forget',
  refreshHelp: 'To use one of these here, connect it again with a new code.',
});

// --- the phone's side: "Connect a computer" (computer-connect.js) ---

/** @type {Readonly<Record<string, ErrorCopy>>} */
const HOST_ERROR_COPY = Object.freeze({
  'no-network': {
    title: 'Not on Wi-Fi',
    detail: 'Join the same Wi-Fi as the computer, or turn on your hotspot and connect the computer to it. If a VPN (such as Proton VPN) is on, pause it or let it allow local network access. Then try again.',
    retry: 'Try again',
  },
  'local-network-denied': {
    title: 'daft.fit needs to use your local network',
    detail: 'Allow daft.fit to find and connect to devices on your local network in your phone\'s settings, then try again.',
    retry: 'Try again',
  },
  'local-network-undeclared': {
    title: 'This version of daft.fit can\'t do this yet',
    detail: 'Connecting a computer needs a newer version of daft.fit on this phone. Update it, then try again.',
    retry: 'Back',
  },
  'expired': {
    title: 'The code ran out',
    detail: 'Nobody connected in time. Show a new code and scan it on the computer straight away.',
    retry: 'Show a new code',
  },
  'closed': {
    title: 'The computer left',
    detail: 'The computer stopped before you allowed it. Nothing was shared. Show a new code to try again.',
    retry: 'Show a new code',
  },
  'proof-rejected': {
    title: 'Something else tried to connect',
    detail: 'A device that didn\'t have the code tried to connect too many times, so the code was stopped. Nothing was shared.',
    retry: 'Show a new code',
  },
  'bad-message': {
    title: 'The computer sent something this phone doesn\'t understand',
    detail: 'Update daft.fit on this phone and on the computer, then try again.',
    retry: 'Try again',
  },
  'unavailable': {
    title: 'Nothing to share yet',
    detail: 'Open daft.fit as a rider first, then try again.',
    retry: 'Back',
  },
  'unknown': {
    title: 'Something went wrong',
    detail: 'Nothing was shared. Try again with a new code.',
    retry: 'Try again',
  },
});

/** @param {string | undefined} code */
function hostErrorCopy(code) {
  return HOST_ERROR_COPY[String(code)] ?? HOST_ERROR_COPY.unknown;
}

const HOST_COPY = Object.freeze({
  heading: 'Connect a computer',
  intro: 'Let a computer see your rides and workouts. At first it can only look at them. Under Connected computers you choose what else it may do.',
  show: 'Show code',
  starting: 'Getting ready…',
  scanHelp: 'On the computer, open daft.fit, choose Connect to your phone, and scan this code.',
  copyLink: 'Copy link',
  copied: 'Link copied. Paste it on the computer.',
  keepOpen: 'Keep this screen open until the computer is connected.',
  confirmMatch: 'Only allow if the computer shows the same numbers.',
  allow: 'Allow',
  dontAllow: 'Don\'t allow',
  sending: 'Sending your rides…',
  doneHeading: 'Done',
  close: 'Done',
  denied: 'You didn\'t allow it. Nothing was shared.',
  cancel: 'Cancel',
});

/** "Allow daft.fit on Linux to see your rides?" @param {string} deviceName */
function allowQuestion(deviceName) {
  return `Allow ${deviceName || 'this computer'} to see your rides?`;
}

/** "Sent 12 rides and 3 workouts to daft.fit on Linux." @param {Record<string, number>} counts @param {string} [deviceName] */
function sentSummary(counts = {}, deviceName = '') {
  /** @param {number} count @param {string} one @param {string} many */
  const plural = (count, one, many) => `${count} ${count === 1 ? one : many}`;
  const parts = [];
  if (counts.rides) parts.push(plural(counts.rides, 'ride', 'rides'));
  if (counts.workouts) parts.push(plural(counts.workouts, 'workout', 'workouts'));
  if (counts.plan) parts.push(plural(counts.plan, 'planned session', 'planned sessions'));
  const to = deviceName ? ` to ${deviceName}` : '';
  if (!parts.length) return `Everything was already on the computer.`;
  const list = parts.length > 1 ? `${parts.slice(0, -1).join(', ')} and ${parts.at(-1)}` : parts[0];
  return `Sent ${list}${to}.`;
}

/** "about 3 minutes", "less than a minute" @param {number} seconds */
function timeLeft(seconds) {
  if (seconds < 60) return 'less than a minute';
  const m = Math.round(seconds / 60);
  return m === 1 ? 'about a minute' : `about ${m} minutes`;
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
  /** @param {number} count @param {string} one @param {string} many */
  const plural = (count, one, many) => `${count} ${count === 1 ? one : many}`;
  if (n('rides')) parts.push(plural(n('rides'), 'ride', 'rides'));
  if (n('workouts')) parts.push(plural(n('workouts'), 'workout', 'workouts'));
  if (n('plan')) parts.push(plural(n('plan'), 'planned session', 'planned sessions'));
  if (!parts.length) return 'Everything on this computer is up to date.';
  const list = parts.length > 1 ? `${parts.slice(0, -1).join(', ')} and ${parts.at(-1)}` : parts[0];
  return `Copied ${list}.`;
}

/** "Copying ride files: 3 of 12…" @param {number} done @param {number} total */
function filesProgress(done, total) {
  return total > 0 ? `Copying ride files: ${Math.min(done + 1, total)} of ${total}…` : COPY.copyingFiles;
}

/**
 * What happened to the rides' files, in plain words; '' when there was
 * nothing to copy. Rides whose file couldn't come are said apart: too large,
 * not on the phone, or not this time.
 * @param {{fetched: string[], failed: Array<{ride: string, code: string}>} | null | undefined} files
 */
function filesSummary(files) {
  if (!files) return '';
  /** @param {number} count @param {string} one @param {string} many */
  const plural = (count, one, many) => `${count} ${count === 1 ? one : many}`;
  const failed = files.failed ?? [];
  const count = (/** @type {string[]} */ codes) => failed.filter((f) => codes.includes(f.code)).length;
  const tooLarge = count(['too-large']);
  const notOnPhone = count(['not-found']);
  const other = failed.length - tooLarge - notOnPhone;
  const parts = [];
  if (files.fetched?.length) parts.push(`Copied the files of ${plural(files.fetched.length, 'ride', 'rides')}, for the full ride analysis.`);
  if (notOnPhone) parts.push(`${plural(notOnPhone, 'ride has', 'rides have')} no file on your phone.`);
  if (tooLarge) parts.push(`${plural(tooLarge, 'ride file is', 'ride files are')} too large to copy (over 16 MB).`);
  if (other) parts.push(`${plural(other, 'ride file', 'ride files')} couldn't be copied this time. Connect again to try again.`);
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
  if (!ms) return 'not yet';
  const s = Math.max(0, Math.round((now - ms) / 1000));
  if (s < 60) return 'just now';
  const m = Math.round(s / 60);
  if (m < 60) return m === 1 ? 'a minute ago' : `${m} minutes ago`;
  const h = Math.round(m / 60);
  if (h < 24) return h === 1 ? 'an hour ago' : `${h} hours ago`;
  const d = Math.round(h / 24);
  return d === 1 ? 'yesterday' : `${d} days ago`;
}

export { ERROR_COPY, COPY, errorCopy, timeLeft, spacedCode, copiedSummary, filesProgress, filesSummary, mergeChanged, ago,
  HOST_ERROR_COPY, HOST_COPY, hostErrorCopy, allowQuestion, sentSummary };
