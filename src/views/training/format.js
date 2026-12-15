//
// Formatting for the Training page.
//

import { dayToDate } from '../../training/dates.js';
import { t, dateLocale } from '../../i18n/index.js';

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

// one formatter per language and options: toLocaleDateString makes a new one
// each time, slow for a list of hundreds of days
const formatters = new Map();
const DATE_FIELDS = ['weekday', 'year', 'month', 'day'];

function fmtDay(day, opts = {weekday: 'short', day: 'numeric', month: 'short'}) {
    const date = dayToDate(day), locale = dateLocale();
    // the same as toLocaleDateString only with a date part asked for (else it adds one) and a valid date
    if(Number.isNaN(date.getTime()) || !DATE_FIELDS.some(f => opts?.[f] !== undefined)) return date.toLocaleDateString(locale, opts);
    const key = `${locale ?? ''}|${JSON.stringify(opts)}`;
    let f = formatters.get(key);
    if(!f) { f = new Intl.DateTimeFormat(locale, opts); formatters.set(key, f); }
    return f.format(date);
}

function fmtMonth(day) {
    return dayToDate(day).toLocaleDateString(dateLocale() ?? 'en-GB', {month: 'long', year: 'numeric'});
}

function fmtTss(x) {
    return Number.isFinite(x) ? String(Math.round(x)) : '–';
}


// the sport label for a workout, '' when its name already says it ("Easy run")
function sportLabelFor(r) {
    const label = sportLabel(r?.sport);
    return label && !String(r?.name ?? '').toLowerCase().includes(label.toLowerCase()) ? label : '';
}

// a ride's sport from intervals.icu or Garmin, in the rider's language; '' for cycling (the default)
function sportLabel(sport) {
    if(!sport || sport === 'cycling') return '';
    const s = String(sport).toLowerCase();
    const key = `sport.${s}`, label = t(key);
    return label !== key ? label : (s.charAt(0).toUpperCase() + s.slice(1)).replace(/_/g, ' ');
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
const LOAD_TAGS = {pace: 'load.tagPace', hr: 'load.tagHr', rpe: 'load.tagRpe', estimate: 'load.tagEstimate', garmin: 'load.tagGarmin', intervals: 'load.tagIntervals'};
function loadTag(source) { return LOAD_TAGS[source] ? t(LOAD_TAGS[source]) : ''; }
function loadTitle(source) { return LOAD_TAGS[source] ? t(`load.${source}`) : ''; }

// a sentence that sends the rider to where a setting lives: {link} becomes a link there
function linkedText(key, href, labelKey) {
    return esc(t(key)).replace('{link}', `<a class="btn btn--quiet" href="${href}">${esc(t(labelKey))}</a>`);
}

export { esc, fmtDuration, fmtHours, fmtDay, fmtMonth, fmtTss, sportLabel, sportLabelFor, syncCounts, garminCounts, loadTag, loadTitle, linkedText };
