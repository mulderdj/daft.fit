// @ts-check
//
// The current athlete's layouts (see tiles.js), kept in local storage and
// kept on this device:
//
//   'layouts:changed'  the layouts in use changed (pages re-render)
//   'layouts:saved'    the athlete saved an edit (the profile is pushed)
//
// A layout that arrives from the account while editing waits until every edit
// ends. Each page saves only its own part (saveSection: Ride, Run or Training, for
// one screen class) into the newest layout, and maintains an isolated draft
// with Undo/Redo history while editing.
//

import { xf } from '../functions.js';
import { riders } from '../riders.js';
import { readLayout } from './tiles.js';

const MAX_HISTORY = 40;
const copy = x => JSON.parse(JSON.stringify(x));

function createLayoutStore({storage, key, dispatch}) {
    let current = null;
    let edits = 0;           // pages editing right now
    let pending = null;      // a layout from the account, waiting for the edits to end
    /** @type {Map<string, {past: any[], present: any, future: any[]}>} */
    const drafts = new Map();

    const draftKey = (section, cls) => `${section}:${cls}`;

    function load() {
        if(current) return current;
        let saved = null;
        try {
            const raw = storage.getItem(key('layouts'));
            saved = raw ? JSON.parse(raw) : null;
        } catch(e) { saved = null; }
        current = readLayout(saved);
        return current;
    }

    function store(next) {
        current = readLayout(next);
        try { storage.setItem(key('layouts'), JSON.stringify(current)); } catch(e) {}
    }

    // an app version from before the run screens sends a layout without them: ours stay
    const keepRun = next => (next && typeof next === 'object' && !next.run ? {...next, run: copy(load().run)} : next);

    return {
        get: () => copy(load()),
        save(next) {
            pending = null;
            store(next);
            dispatch('layouts:changed', copy(current));
            dispatch('layouts:saved', copy(current));
        },
        saveSection(section, cls, value) {
            const base = copy(pending ? readLayout(pending) : load());
            pending = null;
            base[section][cls] = value;
            store(base);
            drafts.delete(draftKey(section, cls));
            dispatch('layouts:changed', copy(current));
            dispatch('layouts:saved', copy(current));
        },
        applyRemote(next) {
            next = keepRun(next);
            if(edits > 0) { pending = next; return; }
            store(next);
            dispatch('layouts:changed', copy(current));
        },
        beginEdit() { edits++; },
        endEdit() {
            edits = Math.max(0, edits - 1);
            if(edits === 0) drafts.clear();
            if(edits === 0 && pending) { const p = pending; pending = null; this.applyRemote(p); }
        },
        get editing() { return edits > 0; },

        // Draft + Undo/Redo buffer per section & screen class
        startDraft(section, cls, initial = undefined) {
            const snap = copy(initial !== undefined ? initial : load()[section][cls]);
            drafts.set(draftKey(section, cls), {past: [], present: snap, future: []});
            return copy(snap);
        },
        getDraft(section, cls) {
            const d = drafts.get(draftKey(section, cls));
            return d ? copy(d.present) : copy(load()[section][cls]);
        },
        hasDraft(section, cls) {
            return drafts.has(draftKey(section, cls));
        },
        updateDraft(section, cls, nextValue, {record = true} = {}) {
            const k = draftKey(section, cls);
            let d = drafts.get(k);
            const nextSnap = copy(nextValue);
            if(!d) {
                d = {past: [], present: copy(load()[section][cls]), future: []};
                drafts.set(k, d);
            }
            if(JSON.stringify(d.present) === JSON.stringify(nextSnap)) return copy(d.present);
            if(record) {
                d.past.push(d.present);
                if(d.past.length > MAX_HISTORY) d.past.shift();
                d.future = [];
            }
            d.present = nextSnap;
            return copy(d.present);
        },
        canUndo(section, cls) {
            return (drafts.get(draftKey(section, cls))?.past.length ?? 0) > 0;
        },
        canRedo(section, cls) {
            return (drafts.get(draftKey(section, cls))?.future.length ?? 0) > 0;
        },
        undo(section, cls) {
            const d = drafts.get(draftKey(section, cls));
            if(!d || d.past.length === 0) return null;
            d.future.push(d.present);
            d.present = d.past.pop();
            return copy(d.present);
        },
        redo(section, cls) {
            const d = drafts.get(draftKey(section, cls));
            if(!d || d.future.length === 0) return null;
            d.past.push(d.present);
            d.present = d.future.pop();
            return copy(d.present);
        },
        discardDraft(section, cls) {
            drafts.delete(draftKey(section, cls));
        },

        // the profile synced through the account
        forProfile: () => copy(load()),
        fromProfile(data) { if(data && data.layouts) this.applyRemote(data.layouts); },
    };
}

const layouts = createLayoutStore({
    storage: {
        getItem: k => { try { return localStorage.getItem(k); } catch(e) { return null; } },
        setItem: (k, v) => localStorage.setItem(k, v),
    },
    key: k => riders.key(k),
    dispatch: (name, v) => xf.dispatch(name, v),
});

export { layouts, createLayoutStore };
