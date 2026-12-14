// @ts-check
//
// <following-feed>: Feed's Following tab: everyone the rider follows, newest
// first: their public rides, and the rides mutual follows shared with
// followers who follow back (their hidden circle, share-circles.js
// mutualRides). Who, when, title, distance, time, climb, power and heart rate.
// Read from the rider's relays and theirs (peer-relays.js).

import { xf } from '../../functions.js';
import { t, onLocaleChange, dateLocale } from '../../i18n/index.js';
import { esc, fmtDuration } from './format.js';
import { fmtDistance } from '../circle-rides.js';
import { daftBackend, sharePosts, shareCircles } from '../../daft-backend/index.js';

const EVERY_MS = 60_000;

class FollowingFeed extends HTMLElement {
    connectedCallback() {
        this.abort = new AbortController();
        const signal = {signal: this.abort.signal};
        /** @type {any[]} */
        this.posts = [];
        this.loading = false;
        this.loadedAt = 0;
        xf.sub('follows:changed', () => { this.loadedAt = 0; this.load(); }, signal);
        xf.sub('circles:changed', () => this.render(), signal);
        xf.sub('db:page', (/** @type {any} */ p) => { if((typeof p === 'string' ? p : p?.page) === 'training') this.load(); }, signal);
        this.offLocale = onLocaleChange(() => this.render());
        this.load();
    }

    disconnectedCallback() {
        this.abort?.abort();
        this.offLocale?.();
    }

    async load() {
        if(this.loading || Date.now() - this.loadedAt < EVERY_MS) { this.render(); return; }
        if(!daftBackend.getFollows().length) { this.posts = []; this.render(); return; }
        this.loading = true;
        this.render();
        try {
            this.posts = await sharePosts.feed({limit: 30});
            this.loadedAt = Date.now();
        } catch { /* offline: keep what we had */ }
        this.loading = false;
        this.render();
    }

    render() {
        /** @type {{pubkey: string, label: string}[]} */
        const follows = daftBackend.getFollows();
        this.hidden = follows.length === 0;
        if(this.hidden) { this.replaceChildren(); return; }
        const names = new Map(follows.map(f => [f.pubkey, f.label]));
        const when = (/** @type {number} */ s) => new Date(s * 1000).toLocaleDateString(dateLocale(), {weekday: 'short', day: 'numeric', month: 'short'});
        // public posts and mutual-only rides, as one list
        /** @type {any[]} */
        let mutual = [];
        try { mutual = shareCircles.mutualRides().filter(r => names.has(r.author)); } catch { /* not started */ }
        const items = [
            ...this.posts.map(p => ({...p, at: p.startS ?? p.createdAt, mutual: false})),
            ...mutual.map(r => ({pubkey: r.author, title: r.summary.name, at: Math.round(r.summary.startMs / 1000), distanceM: r.summary.distanceM,
                durationS: r.summary.durationS, elevationGainM: r.summary.elevationGainM, avgPowerW: r.summary.avgPowerW, avgHrBpm: r.summary.avgHrBpm, mutual: true})),
        ].sort((a, b) => b.at - a.at);
        this.innerHTML = `
            <h2 class="ff__title">${esc(t('follow.feedTitle'))}</h2>
            ${items.length ? `<ul class="ff__list">${items.map(p => {
                const stats = [
                    p.distanceM ? fmtDistance(p.distanceM) : '',
                    p.durationS ? fmtDuration(p.durationS) : '',
                    p.elevationGainM ? `+${Math.round(p.elevationGainM)} m` : '',
                    p.avgPowerW ? `${Math.round(p.avgPowerW)} W` : '',
                    p.avgHrBpm ? `${Math.round(p.avgHrBpm)} bpm` : '',
                ].filter(Boolean);
                return `<li class="ff__post card">
                    <p class="ff__who"><b>${esc(names.get(p.pubkey) || p.pubkey.slice(0, 12))}</b> · ${esc(when(p.at))}${p.mutual ? ` <span class="rm--tag">${esc(t('follow.mutual'))}</span>` : ''}</p>
                    <p class="ff__name">${esc(p.title || t('follow.ride'))}</p>
                    ${stats.length ? `<p class="ff__stats">${stats.map(s => `<span>${esc(s)}</span>`).join('')}</p>` : ''}
                </li>`;
            }).join('')}</ul>`
            : `<p class="ff__empty">${esc(t(this.loading ? 'follow.loading' : 'follow.nothing'))}</p>`}`;
    }
}

if(!customElements.get('following-feed')) customElements.define('following-feed', FollowingFeed);

export { FollowingFeed };
