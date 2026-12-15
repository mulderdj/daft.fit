//
// <day-dialog>: one day of the calendar. Its rides, its plan entries (move
// to another day, remove) and "Plan a workout" from the library. A ride can
// be hidden ("Hide this ride", e.g. a duplicate) and shown again; hidden
// rides stay listed here, greyed, and count nowhere else.
//
// open(day, data) with data = {today, summaries, plan, workouts};
// `actions` defaults to the training history (tests swap it).
//

import './day-dialog.css';
import { showToast } from '../toast.js';
import { history } from '../../training/history.js';
import '@daft/ui/components/zone-bar.js';
import { planStatus, plannedTss, isGoalEvent } from '../../training/plan.js';
import { goalEventsFromPlan, EVENT_TYPES, eventTypeLabel } from '../../training/season.js';
import { esc, fmtDuration, fmtDay, fmtTss, sportLabelFor, loadTag, loadTitle } from './format.js';
import { t, getLocale, dateLocale } from '../../i18n/index.js';
import { intervalsToGraph } from '../workout-graph.js';
import { openRide } from '../analysis/open-ride.js';
import { confirmAction } from '../confirm.js';
import { mediaHtml, fillMedia } from '../media-strip.js';
import { eventRoutePoints, routeFromFile } from '../../training/event-route.js';
import { fmtDistance, fmtClimb } from '../circle-rides.js';
import '../charts/route-map.js';

const GRAPH_HEIGHT = 80;
const minutes = (s) => `${Math.round(s / 60)} min`;
const workoutSeconds = (w) => (w?.intervals ?? []).reduce((a, i) => a + (Number(i.duration) || 0), 0);

const PRIORITY_KEY = {A: 'dd.prioA', B: 'dd.prioB', C: 'dd.prioC'};
// run, ride or activity: the word for this kind of activity in a key (dd.deleteRun, dd.hideRide…)
const kindOf = r => r?.sport === 'running' ? 'Run' : r?.sport === 'cycling' ? 'Ride' : 'Activity';

function goalFormHtml(goalForm, defaultDay) {
    if(!goalForm) {
        return `<div class="dd-goal-bar"><button type="button" class="btn" data-add-goal>${esc(t('dd.addGoalBtn'))}</button></div>`;
    }
    const g = goalForm.goal ?? null;
    const prio = g?.priority ?? 'A';
    const day = g?.day ?? defaultDay;
    const type = g?.eventType ?? '';
    const durMin = g?.targetDurationS ? Math.round(g.targetDurationS / 60) : '';
    const tss = g?.targetTss ?? '';
    const notes = g?.notes ?? '';
    return `
        <form class="dd-goal-form" aria-label="${esc(t(g ? 'dd.editGoal' : 'dd.addGoal'))}">
            <h3 class="dd-sub">${esc(t(g ? 'dd.editGoal' : 'dd.addGoal'))}</h3>
            <div class="dd-goal-grid grid-2">
                <label class="field dd-goal-name">${esc(t('dd.eventName'))}
                    <input type="text" class="input" name="goalName" required maxlength="120" value="${esc(g?.name ?? '')}" placeholder="${esc(t('dd.eventNameHint'))}">
                </label>
                <label class="field">${esc(t('dd.priority'))}
                    <select class="input" name="goalPriority">
                        ${['A', 'B', 'C'].map(p => `<option value="${p}"${prio === p ? ' selected' : ''}>${esc(t(PRIORITY_KEY[p]))}</option>`).join('')}
                    </select>
                </label>
                <label class="field">${esc(t('dd.date'))}
                    <input type="date" class="input" name="goalDay" required value="${esc(day)}">
                </label>
                <label class="field">${esc(t('dd.eventType'))}
                    <select class="input" name="goalType">
                        <option value="">${esc(t('dd.optional'))}</option>
                        ${EVENT_TYPES.map(t => `<option value="${esc(t.key)}"${type === t.key ? ' selected' : ''}>${esc(eventTypeLabel(t.key, getLocale()))}</option>`).join('')}
                    </select>
                </label>
                <label class="field">${esc(t('dd.targetDuration'))}
                    <input type="number" class="input" name="goalDurationMin" min="1" max="10080" step="1" value="${esc(durMin)}" placeholder="${esc(t('dd.eg', {n: 180}))}">
                </label>
                <label class="field">${esc(t('dd.targetTss'))}
                    <input type="number" class="input" name="goalTss" min="1" max="2000" step="1" value="${esc(tss)}" placeholder="${esc(t('dd.eg', {n: 200}))}">
                </label>
                <label class="field dd-goal-notes">${esc(t('dd.notes'))}
                    <input type="text" class="input" name="goalNotes" maxlength="500" value="${esc(notes)}" placeholder="${esc(t('dd.notesHint'))}">
                </label>
                <label class="field dd-goal-notes">${esc(t(g?.route ? 'dd.routeReplace' : 'dd.route'))}
                    <input type="file" class="input" name="goalRoute" accept=".gpx,.tcx,.fit,application/gpx+xml,application/octet-stream">
                </label>
                ${g?.route ? `<label class="rm--check dd-goal-notes"><input type="checkbox" name="goalRouteRemove"> <span>${esc(t('dd.routeRemove', {name: g.route.name || t('dd.routeUnnamed')}))}</span></label>` : ''}
            </div>
            <div class="dd-goal-actions cluster cluster--wrap">
                <button type="submit" class="btn btn--primary">${esc(t(g ? 'dd.saveGoal' : 'dd.addGoalSubmit'))}</button>
                <button type="button" class="btn" data-cancel-goal>${esc(t('common.cancel'))}</button>
            </div>
        </form>`;
}

// a ride's time in each power zone as one thin bar (rides with power only)
function zoneBar(r) {
    const raw = (r.zoneSeconds ?? []).map(s => Number(s) || 0);
    const zones = raw.map((s, i) => ({zone: i + 1, s})).filter(z => z.s > 0);
    if(zones.length === 0) return '';
    const label = t('dd.zones', {zones: zones.map(z => `Z${z.zone} ${minutes(z.s)}`).join(', ')});
    return `<df-zone-bar class="dd-zones" zones="${esc(JSON.stringify(raw))}" label="${esc(label)}"></df-zone-bar>`;
}

// "How hard was it?" 1–10, for a workout without power or heart rate
function rating(r) {
    const buttons = Array.from({length: 10}, (_, i) => i + 1).map(n =>
        `<button type="button" class="dd-rpe" data-rate="${esc(r.id)}" data-rpe="${n}" aria-pressed="${r.rating === n}" aria-label="${esc(t('dd.outOf10', {n}))}">${n}</button>`).join('');
    return `<div class="dd-rating" role="group" aria-label="${esc(t('dd.howHardWas', {name: r.name}))}">
                <span class="dd-rating__label">${esc(t('dd.howHard'))}</span><span class="dd-rating__scale">${buttons}</span>
                <small class="dd-rating__hint">${esc(t('dd.scale'))}</small>
            </div>`;
}

class DayDialog extends HTMLElement {
    constructor() {
        super();
        this.actions = history;
        this.commenter = null; // comments on (sharing): createCommenter(...)
    }

    connectedCallback() {
        this.innerHTML = `<dialog class="dialog day-dialog" aria-label="${esc(t('dd.dialog'))}"></dialog>`;
        this.$dialog = this.querySelector('dialog');
        this.$dialog.addEventListener('click', e => this.onClick(e));
        this.$dialog.addEventListener('change', e => this.onChange(e));
        this.$dialog.addEventListener('submit', e => this.onSubmit(e));
        this.$dialog.addEventListener('input', e => {
            if(e.target.matches('input[type=search]')) this.renderLibrary(e.target.value);
        });
    }

    open(day, data, opts = {}) {
        this.day = day;
        this.data = data;
        this.goalForm = opts.goal ? {mode: 'add'} : null;
        this.render();
        if(typeof this.$dialog.showModal === 'function' && !this.$dialog.open) this.$dialog.showModal();
        else this.$dialog.setAttribute('open', '');
        this.fillGraphs(); // after opening: the profiles take the dialog's width
        this.fillRoutes();
    }

    /**
     * Each event's route on the map, its height profile over the foot: the one kept on the event,
     * else (a group ride planned before routes went along) the circle post's.
     */
    fillRoutes() {
        const goals = goalEventsFromPlan(this.data?.plan ?? []);
        for(const box of /** @type {NodeListOf<HTMLElement>} */ (this.$dialog.querySelectorAll('[data-dd-route]'))) {
            const g = goals.find(x => x.id === box.dataset.ddRoute);
            if(!g) continue;
            const route = g.route;
            const load = route ? async () => eventRoutePoints(route)
                : async () => {
                    const [{findCircleRide}, {groupRouteOf}] = await Promise.all([import('../circle-rides.js'), import('../group-rides.js')]);
                    const n = findCircleRide(String(g.groupRide));
                    const r = n && 'ride' in n ? await groupRouteOf(/** @type {any} */ (n)) : null;
                    if(!r) { box.hidden = true; throw new Error('no route'); }
                    return eventRoutePoints(r);
                };
            fillMedia(box, `dd-${g.id}`, {track: {id: `event:${g.id}:${route?.polyline.length ?? 'group'}`, load}, urlOf: async () => ''});
        }
    }

    // planned workouts: the same profile as in the Workouts list
    fillGraphs() {
        const plan = this.data?.plan ?? [];
        for(const el of this.$dialog.querySelectorAll('.dd-graph[data-graph]')) {
            const entry = plan.find(e => String(e.id) === el.dataset.graph);
            if(!entry?.workout) continue;
            const w = entry.workout;
            const workout = {...w, meta: {...w.meta, duration: w.meta?.duration || workoutSeconds(w)}};
            el.innerHTML = intervalsToGraph(workout, this.data.ftp || 250, {width: el.clientWidth || 320, height: GRAPH_HEIGHT});
        }
    }

    close() {
        if(typeof this.$dialog.close === 'function') this.$dialog.close();
        this.$dialog.removeAttribute('open');
    }

    async onClick(e) {
        const pick = this.data?.readOnly ? null : e.target.closest('.dd-pick');
        if(pick) {
            const workout = (this.data.workouts ?? []).find(w => String(w.id) === pick.dataset.id);
            if(workout) { await this.actions.addPlanEntry(this.day, workout); this.close(); }
            return;
        }
        const analyse = e.target.closest('[data-analyse]');
        if(analyse) { this.close(); openRide(analyse.dataset.analyse, 'training'); return; }
        const group = e.target.closest('[data-open-group]');
        if(group) { this.close(); openRide(group.dataset.openGroup, 'training'); return; }
        const delComment = e.target.closest('[data-del-comment]');
        if(delComment && this.commenter) {
            const id = delComment.dataset.delComment;
            try {
                await this.commenter.remove(id);
                this.data = {...this.data, comments: (this.data.comments ?? []).filter(c => c.id !== id)};
                this.render();
                this.dispatchEvent(new CustomEvent('comments-changed', {bubbles: true, detail: {comments: this.data.comments}}));
            } catch(err) { this.commentError(err); }
            return;
        }
        if(this.data?.readOnly && !e.target.closest('[data-close]')) return;
        const ride = e.target.closest('[data-ride]');
        if(ride) { this.actions.rideWorkout(ride.dataset.ride); this.close(); return; }
        const rate = e.target.closest('[data-rate]');
        if(rate) {
            const rpe = Number(rate.dataset.rpe);
            const ride = (this.data.allSummaries ?? this.data.summaries ?? []).find(s => s.id === rate.dataset.rate);
            this.actions.rateRide(rate.dataset.rate, ride?.rating === rpe ? null : rpe); // the same again takes it away
            this.close();
            return;
        }
        const hide = e.target.closest('[data-hide]');
        if(hide) {
            const id = hide.dataset.hide;
            this.actions.hideRide(id);
            this.close();
            showToast({text: t('dd.hidden'), actionLabel: t('dd.undo'), onAction: () => this.actions.showRide(id)});
            return;
        }
        const show = e.target.closest('[data-show]');
        if(show) { this.actions.showRide(show.dataset.show); this.close(); return; }
        const delRide = e.target.closest('[data-delete-ride]');
        if(delRide) {
            const id = delRide.dataset.deleteRide;
            const item = (this.data.allSummaries ?? this.data.summaries ?? []).find(s => s.id === id);
            const kind = kindOf(item);
            const ok = await confirmAction({
                title: t(`dd.delete${kind}`),
                message: t(`dd.delete${kind}Msg`),
                confirmLabel: t('common.delete'),
                danger: true,
            });
            if(ok) {
                await (this.actions.deleteRide ? this.actions.deleteRide(id) : history.deleteRide(id));
                this.close();
            }
            return;
        }
        const addGoal = e.target.closest('[data-add-goal]');
        if(addGoal) {
            this.goalForm = {mode: 'add'};
            this.render();
            this.fillGraphs();
            this.$dialog.querySelector('input[name="goalName"]')?.focus();
            return;
        }
        const editGoal = e.target.closest('[data-edit-goal]');
        if(editGoal) {
            const goal = goalEventsFromPlan(this.data.plan ?? []).find(g => String(g.id) === editGoal.dataset.editGoal);
            if(goal) {
                this.goalForm = {mode: 'edit', goal};
                this.render();
                this.fillGraphs();
            }
            return;
        }
        const cancelGoal = e.target.closest('[data-cancel-goal]');
        if(cancelGoal) {
            this.goalForm = null;
            this.render();
            this.fillGraphs();
            return;
        }
        const removeGoal = e.target.closest('[data-remove-goal]');
        if(removeGoal) {
            const fn = this.actions.removeGoalEvent ?? this.actions.removePlanEntry;
            if(fn) await fn.call(this.actions, removeGoal.dataset.removeGoal);
            this.close();
            return;
        }
        const remove = e.target.closest('[data-remove]');
        if(remove) {
            const ok = await confirmAction({
                title: t('dd.removeTitle'),
                message: t('dd.removeMsg'),
                confirmLabel: t('common.remove'),
                danger: true,
            });
            if(!ok) return;
            this.actions.removePlanEntry(remove.dataset.remove);
            this.close();
            return;
        }
        if(e.target.closest('[data-close]')) this.close();
    }

    async onSubmit(e) {
        const cform = e.target.closest('.dd-comment-form');
        if(cform) {
            e.preventDefault();
            const text = String(new FormData(cform).get('text') ?? '').trim();
            if(!text || !this.commenter) return;
            try {
                const c = await this.commenter.add(this.day, text);
                if(c) this.data = {...this.data, comments: [...(this.data.comments ?? []), c]};
                this.render();
                this.dispatchEvent(new CustomEvent('comments-changed', {bubbles: true, detail: {comments: this.data.comments}}));
            } catch(err) { this.commentError(err); }
            return;
        }
        const form = e.target.closest('.dd-goal-form');
        if(!form || this.data?.readOnly) return;
        e.preventDefault();
        const fd = new FormData(form);
        const name = String(fd.get('goalName') ?? '').trim();
        if(!name) return;
        const priority = String(fd.get('goalPriority') ?? 'A').trim().toUpperCase();
        const goalDay = String(fd.get('goalDay') ?? this.day).trim() || this.day;
        const eventType = String(fd.get('goalType') ?? '').trim() || null;
        const durMin = Number(fd.get('goalDurationMin'));
        const targetDurationS = Number.isFinite(durMin) && durMin > 0 ? Math.round(durMin * 60) : null;
        const tss = Number(fd.get('goalTss'));
        const targetTss = Number.isFinite(tss) && tss > 0 ? Math.round(tss) : null;
        const notes = String(fd.get('goalNotes') ?? '').trim() || null;
        /** @type {Record<string, any>} */
        const payload = {name, priority, eventType, targetDurationS, targetTss, notes};
        // a route file: read here, kept small on the event (event-route.js)
        const file = /** @type {File | null} */ (fd.get('goalRoute'));
        if(file && file.size) {
            try { payload.route = routeFromFile(new Uint8Array(await file.arrayBuffer()), file.name); }
            catch(err) { showToast({text: err instanceof Error ? err.message : String(err), tone: 'warn'}); return; }
        } else if(fd.get('goalRouteRemove') === 'on') payload.route = null;

        if(this.goalForm?.mode === 'edit' && this.goalForm.goal) {
            await this.actions.updateGoalEvent(this.goalForm.goal.id, {day: goalDay, ...payload});
        } else {
            await this.actions.addGoalEvent(goalDay, payload);
        }
        this.goalForm = null;
        this.close();
    }

    onChange(e) {
        const move = this.data?.readOnly ? null : e.target.closest('input[data-move]');
        if(move && move.value) { this.actions.movePlanEntry(move.dataset.move, move.value); this.close(); }
    }

    render() {
        const {summaries = [], allSummaries, plan = [], today} = this.data;
        const allRides = (allSummaries ?? summaries).filter(s => s.day === this.day);
        const goals = goalEventsFromPlan(plan).filter(g => g.day === this.day);
        const allEntries = plan.filter(e => !e.deleted && !isGoalEvent(e) && e.day === this.day);
        // a planned workout that was completed is one item: the activity, with its plan
        const planOf = r => r.hidden ? null : allEntries.find(e => e.rideId && e.rideId === r.id) ?? null;
        const rides = allRides;
        const entries = allEntries.filter(e => !allRides.some(r => planOf(r) === e));
        const graph = e => e.workout?.intervals?.length ? `<div class="dd-graph workout-list--graph-cont" data-graph="${esc(e.id)}" role="img"
                        aria-label="${esc(t('dd.profile', {d: minutes(workoutSeconds(e.workout))}))}"></div>` : '';
        const planned = e => e?.workout ? t('dd.plannedTss', {n: Math.round(plannedTss(e.workout, this.data.ftp))}) : '';
        const goalMeta = g => [
            eventTypeLabel(g.eventType, getLocale()),
            g.targetDurationS ? fmtDuration(g.targetDurationS) : '',
            g.targetTss ? `${g.targetTss} TSS` : '',
        ].filter(Boolean).join(' · ');
        const ro = !!this.data.readOnly;
        // someone else's activities are never changed here, even with their plan open to change
        const ridesRo = ro || !!this.data.viewing;
        // a ride copied from the rider's phone (onPhone) is deleted on the phone; here it can only be hidden
        // workouts are planned today or later, not on a day that's over
        const canPlan = !ro && !(today && this.day < today);
        const by = e => e.plannedBy?.name ? ` <span class="badge badge-coach" title="${esc(t('dd.plannedBy', {name: e.plannedBy.name}))}">${esc(e.plannedBy.name)}</span>` : '';
        this.$dialog.innerHTML = `
            <div class="dd-head">
                <h2 class="card__title">${esc(fmtDay(this.day, {weekday: 'long', day: 'numeric', month: 'long'}))}</h2>
                <button type="button" class="btn btn--icon" data-close aria-label="${esc(t('common.close'))}">×</button>
            </div>
            ${goals.length ? `<h3 class="dd-sub">${esc(t('dialog.goalEvents'))}</h3><ul class="dd-list dd-goals list-reset">${goals.map(g => `
                <li class="list-row dd-goal" data-priority="${esc(g.priority)}">
                    <div class="list-row__main">
                        <div class="list-row__title"><span class="badge cal-goal__prio" data-priority="${esc(g.priority)}">${esc(g.priority)}</span> ${esc(g.name)}</div>
                        ${goalMeta(g) || g.origin === 'ai' ? `<div class="list-row__meta">${esc(goalMeta(g))}${g.origin === 'ai' ? ' <span class="badge badge-ai">AI</span>' : ''}</div>` : ''}
                        ${g.notes ? `<div class="dd-goal__notes">${esc(g.notes)}</div>` : ''}
                        ${g.route || g.groupRide ? `<div class="dd-route" data-dd-route="${esc(g.id)}">${mediaHtml(`dd-${g.id}`, {track: true})}
                            ${g.route ? `<p class="dd-route__figures">${esc([g.route.name, g.route.distanceM ? fmtDistance(g.route.distanceM) : '', g.route.climbM ? `↑ ${fmtClimb(g.route.climbM)}` : ''].filter(Boolean).join(' · '))}</p>` : ''}</div>` : ''}
                    </div>
                    ${g.groupRide ? `<button type="button" class="btn" data-open-group="${esc(g.groupRide)}">${esc(t('dd.openGroupRide'))}</button>` : ''}
                    ${ro ? '' : `<button type="button" class="btn" data-edit-goal="${esc(g.id)}">${esc(t('dialog.edit'))}</button>
                    <button type="button" class="btn btn--danger" data-remove-goal="${esc(g.id)}">${esc(t('dialog.remove'))}</button>`}
                </li>`).join('')}</ul>` : ''}
            ${ro ? '' : goalFormHtml(this.goalForm, this.day)}
            ${rides.length ? `<h3 class="dd-sub">${esc(t('dialog.activities'))}</h3><ul class="dd-list list-reset">${rides.map(r => { const e = planOf(r); return `
                <li class="list-row dd-ride${r.hidden ? ' is-hidden' : ''}${e ? ' dd-done' : ''}"><div class="list-row__main"><div class="list-row__title">${esc(r.name)}</div>
                    <div class="list-row__meta">${e ? `<span class="badge">${esc(t('dd.done'))}</span> ` : ''}${sportLabelFor(r) ? `${esc(sportLabelFor(r))} · ` : ''}${fmtDuration(r.duration)} · ${fmtTss(r.tss)} TSS${planned(e)}${loadTag(r.loadSource) ? ` <span class="badge cal-load" title="${esc(loadTitle(r.loadSource))}">${loadTag(r.loadSource)}</span>` : ''}${Number.isFinite(r.np) ? ` · NP ${Math.round(r.np)} W` : ''}${r.hidden ? esc(t('dd.hiddenTag')) : ''}${e?.origin === 'intervals' ? ' <span class="badge badge-icu">intervals.icu</span>' : ''}</div>${zoneBar(r)}${e ? graph(e) : ''}</div>
                    ${r.hidden ? '' : `<button type="button" class="btn btn--primary" data-analyse="${esc(r.id)}">${esc(t('dialog.analyse'))}</button>`}
                    ${ridesRo ? '' : r.hidden ?
                      `<button type="button" class="btn" data-show="${esc(r.id)}">${esc(t('dd.show'))}</button>` :
                      `<button type="button" class="btn" data-hide="${esc(r.id)}">${esc(t(`dd.hide${kindOf(r)}`))}</button>`}
                    ${ridesRo || r.onPhone ? '' : `<button type="button" class="btn btn--danger" data-delete-ride="${esc(r.id)}">${esc(t('common.delete'))}</button>`}
                    ${!ridesRo && (r.loadSource === 'rpe' || r.loadSource === 'estimate') ? rating(r) : ''}</li>`; }).join('')}</ul>` : ''}
            ${entries.length ? `<h3 class="dd-sub">${esc(t('dialog.planned'))}</h3><ul class="dd-list list-reset">${entries.map(e => `
                <li class="list-row"><div class="list-row__main"><div class="list-row__title">${esc(e.workout?.meta?.name ?? e.name ?? t('feed.workout'))}</div>
                    <div class="list-row__meta"><span class="badge">${esc(t(`calendar.status.${planStatus(e, today)}`))}</span>
                        ${e.workout ? `${Math.round(plannedTss(e.workout, this.data.ftp))} TSS` : esc(t('dd.unreadable'))}
                        ${e.origin === 'intervals' ? '<span class="badge badge-icu">intervals.icu</span>' : e.origin === 'ai' ? `<span class="badge badge-ai" title="${esc(t('calendar.aiPlanned'))}">AI</span>` : ''}${by(e)}</div>
                    ${graph(e)}</div>
                    ${ro ? '' : `<label class="field dd-move">${esc(t('dd.moveTo'))}<input type="date" class="input" data-move="${esc(e.id)}" value="${esc(e.day)}"></label>
                    ${e.workout && !e.rideId && !this.data.viewing ? `<button type="button" class="btn btn--primary" data-ride="${esc(e.id)}">${esc(t('dialog.rideThisWorkout'))}</button>` : ''}
                    <button type="button" class="btn btn--danger" data-remove="${esc(e.id)}">${esc(t('dialog.remove'))}</button>`}</li>`).join('')}</ul>` : ''}
            ${this.commentsHtml()}
            ${canPlan ? `<h3 class="dd-sub">${esc(t('dialog.planWorkout'))}</h3>
            <input type="search" class="input dd-search" placeholder="${esc(t('dialog.searchWorkouts'))}" aria-label="${esc(t('dialog.searchWorkouts'))}">
            <ul class="dd-library list-reset"></ul>` : ''}`;
        if(canPlan) this.renderLibrary('');
    }

    // the day's comment thread, when comments are on (sharing)
    commentsHtml() {
        if(!this.commenter) return '';
        const list = (this.data.comments ?? []).filter(c => c.day === this.day);
        const when = ms => new Date(ms).toLocaleString(dateLocale(), {day: 'numeric', month: 'short', hour: '2-digit', minute: '2-digit'});
        return `<h3 class="dd-sub">${esc(t('dialog.comments'))}</h3>
            ${list.length ? `<ul class="dd-list dd-comments list-reset">${list.map(c => `
                <li class="list-row dd-comment${c.mine ? ' is-mine' : ''}"><div class="list-row__main">
                    <div class="list-row__meta"><b>${esc(c.author?.name ?? '')}</b>${c.role === 'ai' ? ' <span class="badge">AI</span>' : ''} · ${esc(when(c.createdAt))}${c.rideId ? esc(t('dd.onActivity')) : ''}</div>
                    <div class="dd-comment__text">${esc(c.text)}</div></div>
                    ${c.mine ? `<button type="button" class="btn btn--quiet" data-del-comment="${esc(c.id)}" aria-label="${esc(t('dd.deleteComment'))}">${esc(t('common.delete'))}</button>` : ''}
                </li>`).join('')}</ul>` : ''}
            <form class="dd-comment-form">
                <textarea class="input" name="text" rows="2" maxlength="1000" placeholder="${esc(t('dd.commentHint'))}" aria-label="${esc(t('dd.addComment'))}" required></textarea>
                <button type="submit" class="btn">${esc(t('dialog.send'))}</button>
            </form>
            <p class="card__note dd-comment-error" hidden></p>`;
    }

    commentError(err) {
        const el = this.$dialog.querySelector('.dd-comment-error');
        if(!el) return;
        el.hidden = false;
        el.textContent = err?.message ?? t('dd.commentFailed');
    }

    renderLibrary(query) {
        const q = query.trim().toLowerCase();
        const list = (this.data.workouts ?? [])
            .filter(w => !q || `${w.meta?.name ?? ''} ${w.meta?.category ?? ''}`.toLowerCase().includes(q))
            .slice(0, 50);
        this.$dialog.querySelector('.dd-library').innerHTML = list.length ? list.map(w => `
            <li><button type="button" class="dd-pick list-row" data-id="${esc(w.id)}">${esc(w.meta?.name ?? t('feed.workout'))}</button></li>`).join('') :
            `<li class="card__note">${esc(t('dd.noMatch'))}</li>`;
    }
}

customElements.define('day-dialog', DayDialog);

export { DayDialog };
