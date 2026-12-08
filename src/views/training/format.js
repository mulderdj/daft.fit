//
// Formatting for the Training page.
//

import { dayToDate } from '../../training/dates.js';
import { t } from '../../i18n/index.js';

const esc = (s) => String(s ?? '').replace(/[&<>"']/g, c =>
    ({'&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;'}[c]));

// 3900 s -> "1:05"
function fmtDuration(seconds) {
    const m = Math.round((seconds ?? 0) / 60);
    return `${Math.floor(m / 60)}:${String(m % 60).padStart(2, '0')}`;
}

function fmtHours(hours) {
    return hours >= 10 ? hours.toFixed(0) : hours.toFixed(1);
}

function fmtDay(day, opts = {weekday: 'short', day: 'numeric', month: 'short'}) {
    return dayToDate(day).toLocaleDateString(undefined, opts);
}

function fmtMonth(day) {
    return dayToDate(day).toLocaleDateString('en-GB', {month: 'long', year: 'numeric'});
}

function fmtTss(x) {
    return Number.isFinite(x) ? String(Math.round(x)) : '–';
}

// a ride's sport from intervals.icu; '' for cycling (the default)
const SPORTS = {weighttraining: 'Strength', virtualrun: 'Virtual run', alpineski: 'Ski', backcountryski: 'Ski touring'};

// the sport label for a workout, '' when its name already says it ("Easy run")
function sportLabelFor(r) {
    const label = sportLabel(r?.sport);
    return label && !String(r?.name ?? '').toLowerCase().includes(label.toLowerCase()) ? label : '';
}

function sportLabel(sport) {
    if(!sport || sport === 'cycling') return '';
    const s = String(sport).toLowerCase();
    return SPORTS[s] ?? s.charAt(0).toUpperCase() + s.slice(1);
}

// the intervals.icu sync status: "412 activities · 12 from Strava weren't available"
const SOURCES = {STRAVA: 'Strava', GARMIN_CONNECT: 'Garmin', GARMIN: 'Garmin', WAHOO: 'Wahoo', ZWIFT: 'Zwift',
                 POLAR: 'Polar', SUUNTO: 'Suunto', COROS: 'Coros', UPLOAD: 'uploads', UNKNOWN: 'an unknown source'};

function syncCounts(sync) {
    if(!sync) return '';
    const n = Number(sync.stored) || 0;
    const text = `${n} ${n === 1 ? 'activity' : 'activities'}`;
    const skipped = Object.entries(sync.skipped ?? {}).filter(([, k]) => k > 0)
          .map(([src, k]) => `${k} from ${SOURCES[src] ?? src.charAt(0) + src.slice(1).toLowerCase()}`);
    return skipped.length ? `${text} · ${skipped.join(', ')} weren't available` : text;
}

// the Garmin sync status: "120 activities · 90 days of health data"
function garminCounts(sync) {
    if(!sync) return '';
    const a = Number(sync.activities) || 0, d = Number(sync.days) || 0;
    return `${a} ${a === 1 ? 'activity' : 'activities'} · ${d} ${d === 1 ? 'day' : 'days'} of health data`;
}

// where a workout's load came from, when it isn't power
const LOAD_TAGS = {pace: 'pace', hr: 'HR', rpe: 'RPE', estimate: 'est.'};
const LOAD_TITLES = {
    pace: 'Load from pace against your threshold pace (rTSS)',
    hr: 'Load from heart rate',
    rpe: 'Load from how hard you said it was',
    estimate: 'Estimated load: rate the workout in its day to improve it',
};
function loadTag(source) { return LOAD_TAGS[source] ?? ''; }
function loadTitle(source) { return LOAD_TITLES[source] ?? ''; }

// a sentence that sends the rider to where a setting lives: {link} becomes a link there
function linkedText(key, href, labelKey) {
    return esc(t(key)).replace('{link}', `<a class="btn btn--quiet" href="${href}">${esc(t(labelKey))}</a>`);
}

export { esc, fmtDuration, fmtHours, fmtDay, fmtMonth, fmtTss, sportLabel, sportLabelFor, syncCounts, garminCounts, loadTag, loadTitle, linkedText };
