//
// <training-page>: the Training page. Loads ride summaries and the plan,
// fills in old rides the first time the page is opened (backfill), and
// hands the data to the cards.
//

import { xf } from '../../functions.js';
import { history } from '../../training/history.js';
import { db } from '../../db.js';
import { today } from '../../training/dates.js';
import { countable } from '../../training/merge.js';
import { importFitFiles, importMessage } from '../../training/fit-import.js';
import { currentModel } from '../../training/rider-model.js';
import { coachView } from '../../coach/viewing.js';
import { isCoach } from '../../coach/role.js';
import '../coach-bar.js';
import { api } from '../../account/api.js';
import { riders } from '../../riders.js';
import { createCommenter, unreadComments, markCommentsRead } from '../../coach/comments.js';
import { showToast } from '../toast.js';
import './calendar.js';
import './day-dialog.js';
import './form-card.js';
import './week-card.js';
import './health-card.js';
import './hr-thresholds.js';
import './progress-cards.js';
import { TrainingLayout } from './training-layout.js';
import './readiness-card.js';
import './model-cards.js';
import './insight-cards.js';
import './running-card.js';
import './run-progress-cards.js';
import './feed.js';

// the three views of training: what happened (feed), what's next (plan) and
// how it's going (progress); each on its own page
const VIEWS = {
    feed:     {page: 'training', title: 'Feed'},
    plan:     {page: 'plan',     title: 'Plan'},
    progress: {page: 'progress', title: 'Progress'},
};

// Progress's cards by topic (chips); a card can be in more than one. Each
// card also says which sports it covers (a tag after its title): cycling,
// running, all sports, or nothing (health)
const TOPICS = [
    ['all', 'All'], ['cycling', 'Cycling'], ['running', 'Running'], ['load', 'Load'], ['health', 'Health'],
];
const PROGRESS_CARDS = [
    ['form', '<form-card class="card tp-form"></form-card>', 'load', 'all'],
    ['volume', '<volume-card class="card"></volume-card>', 'load cycling running', 'all'],
    ['ftp', '<ftp-card class="card"></ftp-card>', 'cycling', 'cycling'],
    ['zones', '<zones-card class="card"></zones-card>', 'cycling', 'cycling'],
    ['curve', '<curve-card class="card"></curve-card>', 'cycling', 'cycling'],
    ['model', '<model-card class="card"></model-card>', 'cycling', 'cycling'],
    ['profile', '<profile-card class="card"></profile-card>', 'cycling', 'cycling'],
    ['durability', '<durability-card class="card"></durability-card>', 'cycling', 'cycling'],
    ['health', '<health-card class="card tp-health" hidden></health-card>', 'health', ''],
    ['readiness-perf', '<readiness-perf-card class="card"></readiness-perf-card>', 'health cycling', 'cycling'],
    ['weight', '<weight-card class="card"></weight-card>', 'health cycling', 'cycling'],
    ['running', '<running-card class="card"></running-card>', 'running', 'running'],
    ['run-fitness', '<run-fitness-card class="card"></run-fitness-card>', 'running', 'running'],
    ['pace-curve', '<pace-curve-card class="card"></pace-curve-card>', 'running', 'running'],
    ['run-efficiency', '<run-efficiency-card class="card"></run-efficiency-card>', 'running', 'running'],
    ['run-load', '<run-load-card class="card"></run-load-card>', 'running load', 'running'],
    ['run-form', '<run-form-card class="card"></run-form-card>', 'running', 'running'],
    ['efficiency', '<efficiency-card class="card"></efficiency-card>', 'cycling', 'cycling'],
    ['decoupling', '<decoupling-card class="card"></decoupling-card>', 'cycling', 'cycling'],
    ['compliance', '<compliance-card class="card"></compliance-card>', 'load', 'all'],
];

// .fit files read once per visit, whichever view opens first
let backfill = {done: false, running: false};

class TrainingPage extends HTMLElement {
    connectedCallback() {
        this.view = VIEWS[this.getAttribute('view') ?? 'feed'] ? (this.getAttribute('view') ?? 'feed') : 'feed';
        this.pageName = VIEWS[this.view].page;
        // the workout library as it is now: its change events may have fired before this page existed
        this.state = {ftp: db.ftp > 0 ? db.ftp : 250, weight: db.weight > 0 ? db.weight : 75, workouts: db.workouts ?? []};
        const head = `
            <header class="page-head">
                <span class="page-head__rider" data-rider-slot></span>
                <h1 class="page-head__title">${VIEWS[this.view].title}</h1>
                ${this.view === 'plan' ? `<div class="segmented" role="group" aria-label="Plan">
                    <button type="button" class="segmented__opt" aria-pressed="true">Calendar</button>
                    <button type="button" class="segmented__opt" data-go="workouts" aria-pressed="false">Library</button>
                </div>` : ''}
                ${this.view === 'feed' ? `<button type="button" class="btn btn--icon page-head__import" data-import-fit aria-label="Import .fit files" title="Import .fit files">
                    <svg viewBox="0 0 24 24" width="22" height="22" aria-hidden="true"><path d="M12 15V4M7.5 8.5 12 4l4.5 4.5M5 14v4.5A1.5 1.5 0 0 0 6.5 20h11a1.5 1.5 0 0 0 1.5-1.5V14"/></svg>
                </button>
                <input type="file" class="tp-file" accept=".fit,application/vnd.ant.fit" multiple hidden>` : ''}
                ${this.view === 'progress' ? `<button type="button" class="btn btn--icon page-head__layout" data-tl-edit aria-label="Edit layout" title="Edit layout" aria-pressed="false">
                    <svg viewBox="0 0 24 24" width="22" height="22" aria-hidden="true"><path d="M3 3h8v8H3zm2 2v4h4V5zm8-2h8v5h-8zm2 2v1h4V5zm-2 5h8v11h-8zm2 2v7h4v-7zM3 13h8v8H3zm2 2v4h4v-4z"/></svg>
                </button>` : ''}
                <button type="button" class="btn btn--icon page-head__gear" data-go="settings" aria-label="Settings" title="Settings">
                    <svg width="22" height="22" aria-hidden="true"><use href="#icon--settings"></use></svg>
                </button>
            </header>
            <coach-bar></coach-bar>`;
        const status = `<p class="tp-status card__note" hidden></p>`;
        if(this.view === 'feed') {
            const coachEmpty = isCoach();
            this.innerHTML = `${head}
                ${status}
                <div class="tp-empty empty" hidden>
                    <h2 class="empty__title">${coachEmpty ? 'No athlete activities yet' : 'No activities yet'}</h2>
                    <p>${coachEmpty
                        ? 'Accept athlete sharing invites in your account menu to review their activities, plans and progress here.'
                        : 'Record a ride in Soigneur, import .fit files, or connect Garmin or intervals.icu in your account menu to see your activities, plan and progress here.'}</p>
                </div>
                <div class="training training--feed">
                    <readiness-card class="card tp-readiness"></readiness-card>
                    <next-up class="card tp-next"></next-up>
                    <activity-feed class="tp-feed"></activity-feed>
                </div>
                <day-dialog></day-dialog>`;
        } else if(this.view === 'plan') {
            this.innerHTML = `${head}${status}
                <div class="training training--plan">
                    <training-calendar class="card tp-calendar"></training-calendar>
                    <week-card class="card tp-week"></week-card>
                </div>
                <day-dialog></day-dialog>`;
        } else {
            this.innerHTML = `${head}
                <div class="tp-tools tp-tools--progress">
                    <div class="segmented tp-topics" role="group" aria-label="Topic">${TOPICS.map(([k, label]) =>
                        `<button type="button" class="segmented__opt" data-topic="${k}" aria-pressed="${k === 'all'}">${label}</button>`).join('')}</div>
                </div>
                ${status}
                <div class="tp-layout"></div>
                <div class="training training--progress">${PROGRESS_CARDS.map(([, html]) => html).join('')}</div>
                <day-dialog></day-dialog>`;
            const grid = this.querySelector('.training');
            const cards = {};
            PROGRESS_CARDS.forEach(([id, , topics, sport], i) => {
                const el = /** @type {HTMLElement} */ (grid.children[i]);
                el.dataset.topics = topics;
                if(sport) el.dataset.sport = sport;
                cards[id] = el;
            });
            this.layout = new TrainingLayout({button: this.querySelector('[data-tl-edit]'), tools: this.querySelector('.tp-tools'), bar: this.querySelector('.tp-layout'), grid, cards});
            this.querySelector('.tp-topics').addEventListener('click', e => {
                const b = /** @type {HTMLElement} */ (e.target)?.closest?.('[data-topic]');
                if(!b) return;
                const topic = b.getAttribute('data-topic') ?? 'all';
                for(const o of this.querySelectorAll('[data-topic]')) o.setAttribute('aria-pressed', String(o === b));
                if(topic === 'all') grid.removeAttribute('data-topic');
                else grid.setAttribute('data-topic', topic);
                for(const el of grid.children) /** @type {any} */ (el).checkVisible?.();
            });
        }
        this.$status = this.querySelector('.tp-status');
        this.$empty = this.querySelector('.tp-empty');
        this.$dialog = this.querySelector('day-dialog');
        this.$file = this.querySelector('.tp-file');
        this.querySelector('[data-import-fit]')?.addEventListener('click', () => this.$file.click());
        this.$file?.addEventListener('change', () => this.importFiles());
        this.querySelector('.page-head').addEventListener('click', e => {
            const go = /** @type {HTMLElement} */ (e.target)?.closest?.('[data-go]')?.getAttribute('data-go');
            if(go) xf.dispatch('ui:page-set', go);
        });

        this.abort = new AbortController();
        const signal = {signal: this.abort.signal};
        // load only while this view is shown; otherwise when it next is
        this.current = '';
        xf.sub('db:page', page => {
            this.current = page;
            if(page === this.pageName) this.onShow();
        }, signal);
        xf.sub('db:ftp', x => { this.state.ftp = x; this.refresh(); }, signal);
        xf.sub('db:weight', x => { this.state.weight = x; }, signal);
        xf.sub('db:workouts', x => { this.state.workouts = x ?? []; }, signal);
        xf.sub('training:changed', () => this.refresh(), signal);
        xf.sub('activity:restore', () => this.refresh(), signal);
        xf.sub('coach:viewing', async () => {
            const imp = this.querySelector('[data-import-fit]');
            if(imp) imp.hidden = !!coachView.viewing();
            this.$status.hidden = true;
            await this.refresh();
            this.noticeComments();
        }, signal);
        // a comment added or deleted in the day dialog: the calendar's counts follow
        this.addEventListener('comments-changed', e => {
            this.state.comments = e.detail.comments ?? [];
            this.push();
        }, signal);
        this.addEventListener('day-open', e => this.$dialog?.open(e.detail.day, this.data(), {goal: !!e.detail.goal}), signal);
    }

    get shown() { return this.current === this.pageName; }

    // the data to every card of this view
    push() {
        const d = this.data();
        for(const el of this.querySelectorAll('.training > *')) el.data = d;
    }

    disconnectedCallback() {
        this.abort?.abort();
        this.layout?.destroy();
    }

    // the cards and the calendar count only rides that aren't hidden; the
    // day dialog lists every ride (allSummaries) so a hidden one can be shown
    // viewing a shared athlete: their numbers, read-only, with their model
    data() {
        const all = this.state.summaries ?? [];
        const base = {...this.state, comments: this.commenter ? (this.state.comments ?? []) : [], summaries: countable(all), allSummaries: all, today: today()};
        const v = this.athlete;
        if(!v) return base;
        return {...base, ftp: v.profile.ftp, weight: v.profile.weight, model: v.model, viewing: v.viewing, readOnly: !v.viewing?.plan};
    }

    async onShow() {
        this.stale = false;
        await this.refresh(true);
        this.noticeComments();
        if(backfill.done || backfill.running || coachView.viewing()) return;
        backfill.running = true;
        try {
            const result = await history.backfill({
                ftp: this.state.ftp, weight: this.state.weight,
                onProgress: ({done, total}) => {
                    if(total === 0) return;
                    this.$status.hidden = done >= total;
                    this.$status.textContent = `Reading ${done} of ${total} activities…`;
                },
            });
            // runs: their files read once for the running progress cards
            await history.backfillRuns({
                onProgress: ({done, total}) => {
                    if(total === 0) return;
                    this.$status.hidden = done >= total;
                    this.$status.textContent = `Reading ${done} of ${total} runs…`;
                },
            });
            backfill.done = true;
            if(result.skipped.length) {
                this.$status.hidden = false;
                this.$status.textContent = `${result.skipped.length} ${result.skipped.length === 1 ? 'activity' : 'activities'} could not be read and ${result.skipped.length === 1 ? 'is' : 'are'} left out.`;
            }
        } catch(e) {
            console.warn(':training :backfill', e);
        } finally {
            backfill.running = false;
        }
        this.refresh();
    }

    // rides from other devices or apps (e.g. a Garmin export), as .fit files
    async importFiles() {
        const files = [...(this.$file.files ?? [])];
        this.$file.value = '';
        if(files.length === 0) return;
        this.$status.hidden = false;
        this.$status.textContent = `Reading ${files.length} file${files.length === 1 ? '' : 's'}…`;
        try {
            const result = await importFitFiles(files, {ftp: this.state.ftp, weight: this.state.weight});
            this.$status.textContent = importMessage(result);
        } catch(e) {
            console.warn(':training :import', e);
            this.$status.textContent = 'The files could not be imported.';
        }
        this.refresh();
    }

    // force: load even if this view isn't on screen (it's about to be)
    async refresh(force = false) {
        if(!force && !this.shown) { this.stale = true; return; }
        const token = (this._refreshToken = Symbol());
        const source = coachView.source();
        // the day dialog writes to the athlete's plan when allowed, else to the rider's own
        if(this.$dialog) this.$dialog.actions = coachView.actions() ?? history;
        // comments: on your own days when signed in, on an athlete's with the comment permission
        const v = coachView.viewing();
        const signedIn = !!riders.current()?.account?.token;
        this.commenter = !signedIn ? null : v ? (v.comment ? createCommenter({api, athleteId: v.athlete.id}) : null) : createCommenter({api});
        if(this.$dialog) this.$dialog.commenter = this.commenter;
        const comments = this.commenter ? await this.commenter.list().catch(() => this.state.comments ?? []) : [];
        if(this._refreshToken !== token) return;
        this.state.comments = comments;
        const team = coachView.team();
        this.toggleAttribute('data-team', !!team);
        if(team) return this.refreshTeam(team);
        if(source) return this.refreshAthlete(source, token);
        this.athlete = null;
        // a coach account has no training of its own: nothing to show until an athlete is chosen
        if(isCoach()) {
            this.state.summaries = []; this.state.plan = []; this.state.wellness = []; this.state.comments = [];
            if(this.$empty) this.$empty.hidden = true;
            this.push();
            return;
        }
        try {
            const [summaries, plan, wellness] = await Promise.all([
                history.summaries(), history.planEntries(), history.wellnessDays()]);
            if(this._refreshToken !== token) return;
            this.state.summaries = summaries;
            this.state.plan = plan;
            this.state.wellness = wellness;
        } catch(e) {
            return; // database not open yet
        }
        const d = this.data();
        const empty = d.allSummaries.length === 0 && d.plan.length === 0;
        if(this.$empty) this.$empty.hidden = !empty;
        this.push();
    }

    // new comments by others on the days shown: a notice, then marked read
    async noticeComments() {
        if(this.view !== 'feed' || !this.commenter || !riders.current()?.account?.token) return;
        const v = coachView.viewing();
        const me = riders.current()?.account?.accountId ?? null;
        const unread = await unreadComments(api);
        const row = unread.find(u => u.athleteId === (v ? v.athlete.id : me));
        if(!row) return;
        showToast({text: `${row.count} new comment${row.count === 1 ? '' : 's'} from ${row.authors.join(', ')}: see the 💬 days on the calendar.`, tone: 'info', duration: 8000});
        await markCommentsRead(api, row.athleteId);
        xf.dispatch('shares:changed', Date.now());
    }

    // all athletes at once (a coach's team): the Feed mixes their rides, each
    // tagged with its athlete; Plan and Progress ask for one athlete
    async refreshTeam(team) {
        this.athlete = null;
        if(this.$empty) this.$empty.hidden = true;
        if(this.view !== 'feed') {
            this.$status.hidden = false;
            this.$status.textContent = this.view === 'plan'
                ? 'Choose one athlete above to see and plan their calendar.'
                : 'Choose one athlete above to see their progress.';
            return;
        }
        this.$status.hidden = true;
        const tag = (list, a) => list.map(x => ({...x, athlete: {id: a.athlete.id, name: a.athlete.displayName || a.athlete.username}}));
        const each = await Promise.all(team.map(async a => {
            const [summaries, comments] = await Promise.all([
                a.source.summaries().catch(() => []),
                a.comment ? createCommenter({api, athleteId: a.athlete.id}).list().catch(() => []) : [],
            ]);
            return {summaries: tag(summaries, a), comments: tag(comments, a)};
        }));
        if(coachView.team()?.length !== team.length) return; // switched meanwhile
        this.state.summaries = each.flatMap(e => e.summaries);
        this.state.comments = each.flatMap(e => e.comments);
        this.state.plan = [];
        this.state.wellness = [];
        this.push();
    }

    async refreshAthlete(source, token = this._refreshToken) {
        const viewing = coachView.viewing();
        try {
            const [profile, summaries, plan, wellness] = await Promise.all([
                source.profile(), source.summaries(), source.planEntries(), source.wellnessDays()]);
            if(this._refreshToken !== token || coachView.source() !== source) return; // switched meanwhile
            this.state.summaries = summaries;
            this.state.plan = plan;
            this.state.wellness = wellness;
            const t = today();
            const model = currentModel({summaries: countable(summaries), today: t, ftp: profile.ftp, typedWprime: profile.wprime,
                                        settings: {mode: 'ask', use: null, table: 'men'}});
            this.athlete = {profile, model, viewing};
        } catch(e) {
            if(this._refreshToken !== token || coachView.source() !== source) return;
            this.$status.hidden = false;
            this.$status.textContent = `${viewing?.athlete?.displayName ?? 'This athlete'}'s training could not be loaded: ${e.message}`;
            return;
        }
        this.$status.hidden = true;
        if(this.$empty) this.$empty.hidden = true;
        this.push();
    }
}

customElements.define('training-page', TrainingPage);

export { TrainingPage };
