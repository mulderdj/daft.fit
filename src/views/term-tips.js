// @ts-check
//
// Tap a figure's label to learn what it means. Every <dt> whose text is a
// glossary term (glossary.js), and any element with data-term="<key>", gets a
// dotted underline; a tap, click, Enter or Space opens a small popup beside
// it, in the top layer (above dialogs). A tap elsewhere, Escape, scrolling or
// a second tap closes it. The tap is caught before it reaches the card under
// the label, so it doesn't also open a ride or toggle an interval.
//

import { termKey, termFor } from './glossary.js';

const SELECTOR = 'dt, [data-term]:not(.term)';

function esc(s) {
    return String(s).replace(/[&<>"']/g, c => ({'&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;'})[c]);
}

function keyOf(el) {
    const given = el.getAttribute('data-term');
    if(given) return termFor(given) ? given : termKey(given);
    return termKey(el.textContent);
}

/** @param {ParentNode} root */
function tagTerms(root = document) {
    const els = /** @type {HTMLElement[]} */ ([...root.querySelectorAll(SELECTOR)]);
    if(root instanceof HTMLElement && root.matches(SELECTOR)) els.unshift(root);
    for(const el of els) {
        if(el.classList.contains('term') || el.dataset.termTagged) continue;
        // inside a button or link a second control can't go: leave it
        if(el.parentElement?.closest('button, a, [role="button"]')) continue;
        const key = keyOf(el);
        if(!key) continue;
        el.dataset.termTagged = key;
        let target = el;
        if(el.tagName === 'DT') {
            // a <dt> keeps its role in the list; its text goes in a button
            const button = el.ownerDocument.createElement('button');
            button.type = 'button';
            button.append(...el.childNodes);
            target = button;
            el.append(target);
        } else if(el.tagName !== 'BUTTON') {
            target.tabIndex = 0;
            target.setAttribute('role', 'button');
        }
        target.dataset.term = key;
        target.classList.add('term');
        target.setAttribute('aria-haspopup', 'dialog');
        target.setAttribute('aria-expanded', 'false');
    }
}

function createTermTips(doc = document) {
    let tip = null;
    /** @type {HTMLElement | null} */
    let openFor = null;

    function popup() {
        if(tip) return tip;
        tip = doc.createElement('div');
        tip.className = 'term-tip';
        tip.setAttribute('role', 'dialog');
        tip.id = 'term-tip';
        tip.hidden = true;
        if('popover' in tip) tip.setAttribute('popover', 'manual');
        doc.body.append(tip);
        return tip;
    }

    function place(el) {
        const r = el.getBoundingClientRect();
        const vw = doc.documentElement.clientWidth || window.innerWidth;
        const vh = window.innerHeight;
        const w = tip.offsetWidth || 280, h = tip.offsetHeight || 100;
        const left = Math.max(8, Math.min(r.left, vw - w - 8));
        const below = r.bottom + 6;
        const top = below + h <= vh - 8 || r.top - h - 6 < 8 ? below : r.top - h - 6;
        tip.style.left = `${Math.round(left)}px`;
        tip.style.top = `${Math.round(Math.max(8, top))}px`;
    }

    function show(el) {
        const entry = termFor(el.dataset.term);
        if(!entry) return;
        if(openFor && openFor !== el) hide();
        const t = popup();
        t.innerHTML = `<strong class="term-tip__title">${esc(entry.title)}</strong><p>${esc(entry.text)}</p>`;
        t.setAttribute('aria-label', entry.title);
        t.hidden = false;
        try { if(t.showPopover && !t.matches(':popover-open')) t.showPopover(); } catch(e) {}
        openFor = el;
        el.setAttribute('aria-expanded', 'true');
        el.setAttribute('aria-controls', t.id);
        place(el);
    }

    function hide() {
        if(!tip || tip.hidden) { openFor = null; return; }
        try { if(tip.hidePopover && tip.matches(':popover-open')) tip.hidePopover(); } catch(e) {}
        tip.hidden = true;
        openFor?.setAttribute('aria-expanded', 'false');
        openFor = null;
    }

    function termAt(target) {
        const el = target instanceof Element ? target.closest('.term') : null;
        return /** @type {HTMLElement | null} */ (el);
    }

    // capture: before the card's own click handler sees the tap
    const onClick = e => {
        const el = termAt(e.target);
        if(!el) {
            if(tip && !tip.hidden && !tip.contains(/** @type {Node} */ (e.target))) hide();
            return;
        }
        e.preventDefault();
        e.stopPropagation();
        if(openFor === el) hide(); else show(el);
    };
    const onKey = e => {
        if(e.key === 'Escape' && openFor) {
            const back = openFor;
            hide();
            back.focus?.();
            e.stopPropagation();
            return;
        }
        if(e.key !== 'Enter' && e.key !== ' ') return;
        const el = termAt(e.target);
        if(!el) return;
        e.preventDefault();
        e.stopPropagation();
        if(openFor === el) hide(); else show(el);
    };
    const onScroll = () => { if(openFor) hide(); };

    let queued = false;
    const observer = new MutationObserver(() => {
        if(queued) return;
        queued = true;
        (window.requestAnimationFrame ?? setTimeout)(() => { queued = false; tagTerms(doc); });
    });

    function start() {
        tagTerms(doc);
        doc.addEventListener('click', onClick, true);
        doc.addEventListener('keydown', onKey, true);
        window.addEventListener('scroll', onScroll, {capture: true, passive: true});
        window.addEventListener('resize', onScroll, {passive: true});
        observer.observe(doc.body, {childList: true, subtree: true});
    }

    function stop() {
        hide();
        doc.removeEventListener('click', onClick, true);
        doc.removeEventListener('keydown', onKey, true);
        window.removeEventListener('scroll', onScroll, true);
        window.removeEventListener('resize', onScroll);
        observer.disconnect();
        tip?.remove();
        tip = null;
    }

    return {start, stop, show, hide, isOpen: () => !!openFor};
}

// the app's one instance (views.js)
function startTermTips(doc = document) {
    const tips = createTermTips(doc);
    if(doc.body) tips.start();
    else doc.addEventListener('DOMContentLoaded', () => tips.start(), {once: true});
    return tips;
}

export { createTermTips, startTermTips, tagTerms };
