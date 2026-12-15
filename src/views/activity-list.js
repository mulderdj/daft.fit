import { xf, formatDate, escapeHtml, } from '../functions.js';
import { models } from '../models/models.js';
import { formatTime, } from '../utils.js';
import { openRide } from './analysis/open-ride.js';
import { t, onLocaleChange } from '../i18n/index.js';

class ActivityList extends HTMLElement {
    constructor() {
        super();
        this.capacity = 3;
        this.index = 0;
    }
    connectedCallback() {
        const self = this;
        this.abortController = new AbortController();
        this.signal = { signal: self.abortController.signal };
        // the empty list's note (workouts.css) in the rider's language
        const emptyText = () => this.style.setProperty('--empty-text', JSON.stringify(t('settings.noActivities')));
        emptyText();
        this.abortController.signal.addEventListener('abort', onLocaleChange(emptyText));

        xf.sub('activity:add', self.onAdd.bind(this), this.signal);
        xf.sub('db:activity', self.onRestore.bind(this), this.signal);
        xf.sub('activity:trimmed', ids => {
            for(const id of ids ?? []) this.querySelector(`activity-item[data-id="${CSS.escape(id)}"]`)?.remove();
        }, this.signal);
    }
    disconnectedCallback() {
        this.abortController.abort();
    }
    onAdd(activity) {
        const self = this;
        self.insertAdjacentHTML("afterbegin", self.template(this.index, activity));

        if(this.childElementCount > 3) {
            self.removeChild(self.lastElementChild);
        }

        this.index++;
    }
    onRestore(activities) {
        // all at once: one parse for hundreds of rides, not one each
        this.insertAdjacentHTML("beforeend", activities.map(a => this.template(this.index, a)).join(''));
    }
    id(data) {
        return data.id;
    }
    name(data) {
        return data.name;
    }
    date(data) {
        return formatDate({
            date: new Date(data.timestamp),
            separator: '/',
            year: false,
        });
    }
    duration(data) {
        return `${Math.ceil(data.duration / 60)} min`;
    }
    template(i, data) {
        const id = escapeHtml(this.id(data));
        const rawName = this.name(data);
        const name = escapeHtml(rawName);
        return `
            <activity-item id="i${i}--activity--item" class="list-row activity" data-id="${id}">
                <div class="list-row__main">
                    <div id="i${i}--activity--date" class="list-row__title activity--name">${name}</div>
                    <div class="list-row__meta">
                        <span class="activity--date">${this.date(data)}</span> ·
                        <span id="i${i}--activity--duration" class="activity--duration">${this.duration(data)}</span>
                    </div>
                </div>
                <button type="button" class="btn btn--secondary" data-analyse="${id}" data-i18n="workouts.analyse" aria-label="${escapeHtml(t('workouts.analyseAria', {name: rawName}))}">${escapeHtml(t('workouts.analyse'))}</button>
                <view-action on="click" action=":download" topic=":activity:${id}">
                    <button type="button" class="btn btn--icon" aria-label="${escapeHtml(t('workouts.downloadFitAria', {name: rawName}))}">
                        <svg width="24" height="24"><use href="#icon-save" /></svg>
                    </button>
                </view-action>
                <view-action on="click" action=":remove" topic=":activity:${id}">
                    <button type="button" class="btn btn--icon btn--danger" aria-label="${escapeHtml(t('workouts.deleteWorkout', {name: rawName}))}">
                        <svg width="24" height="24"><use href="#icon-delete" /></svg>
                    </button>
                </view-action>
            </activity-item>
        `;
    }
}

// Analyse: the ride page, coming back to Workouts
document.addEventListener('click', e => {
    const b = e.target.closest?.('activity-list [data-analyse]');
    if(b) openRide(b.dataset.analyse, 'workouts');
});

customElements.define('activity-list', ActivityList);

class ActivityItem extends HTMLElement {
    constructor() {
        super();
    }
    connectedCallback() {
        const self = this;
        this.abortController = new AbortController();
        this.signal = { signal: self.abortController.signal };
        this.id = this.dataset.id;

        xf.sub(`action:activity:${self.id}`, this.onAction.bind(this), this.signal);
    }
    disconnectedCallback() {
        this.abortController.abort();
        clearTimeout(this.disarmTimer);
    }
    arm() {
        const $btn = this.querySelector('.btn--danger');
        const label = $btn?.getAttribute('aria-label') ?? '';
        this.dataset.armed = '1';
        $btn?.setAttribute('aria-label', t('workouts.tapAgainDelete'));
        this.disarmTimer = setTimeout(() => {
            delete this.dataset.armed;
            $btn?.setAttribute('aria-label', label);
        }, 4000);
    }
    onAction(action) {
        if(action === ':remove') {
            // rides on this device exist nowhere else: the first tap asks,
            // a second tap within a few seconds deletes
            if(this.dataset.armed) {
                clearTimeout(this.disarmTimer);
                models.activity.remove(this.id);
                this.remove();
            } else {
                this.arm();
            }
            return;
        }
        if(action === ':download') {
            models.activity.download(this.id);
            return;
        }
    }
}

customElements.define('activity-item', ActivityItem);
