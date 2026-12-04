/**
 * @jest-environment jsdom
 */
import { termKey, termFor, GLOSSARY, LABELS } from '../../src/views/glossary.js';
import { createTermTips, tagTerms } from '../../src/views/term-tips.js';

const flush = () => new Promise(r => setTimeout(r, 20));

describe('the glossary', () => {
    test('labels as the cards write them find their term', () => {
        expect(termKey('TSS')).toBe('tss');
        expect(termKey(' IF ')).toBe('if');
        expect(termKey('Efficiency (NP/HR)')).toBe('ef');
        expect(termKey('Power:HR drift')).toBe('decoupling');
        expect(termKey('% FTP')).toBe('pctFtp');
        expect(termKey('W′')).toBe('wprime');
        expect(termKey('Resting HR')).toBe('restingHr');
        expect(termKey('VAM')).toBe('vam');
    });

    test('ordinary words are left alone', () => {
        for(const w of ['Time', 'Distance', 'Average', 'Max', 'Duration', 'Rides', 'Battery', 'Device', 'HR', '', null]) expect(termKey(w)).toBeNull();
    });

    test('every label leads to an entry with a title and a text', () => {
        for(const key of new Set(Object.values(LABELS))) {
            expect(GLOSSARY[key]).toBeTruthy();
            expect(termFor(key).title.length).toBeGreaterThan(1);
            expect(termFor(key).text.length).toBeGreaterThan(20);
        }
    });
});

describe('term tips', () => {
    let tips;
    beforeEach(() => {
        document.body.innerHTML = `
            <div class="card" id="card"><dl class="facts">
                <div><dt>TSS</dt><dd>84</dd></div>
                <div><dt>IF</dt><dd>0.81</dd></div>
                <div><dt>Time</dt><dd>1:02:00</dd></div>
            </dl><span data-term="vam" id="vam">VAM</span>
            <button type="button" id="btn"><dl><dt>NP</dt></dl></button></div>`;
        tips = createTermTips(document);
        tips.start();
    });
    afterEach(() => tips.stop());

    test('known labels get a button with a dotted underline; others and labels inside buttons don\'t', () => {
        const [tss, iff, time] = document.querySelectorAll('.facts dt');
        expect(tss.querySelector('button.term')?.dataset.term).toBe('tss');
        expect(tss.textContent).toBe('TSS');
        expect(iff.querySelector('.term')).toBeTruthy();
        expect(time.querySelector('.term')).toBeNull();
        expect(document.getElementById('vam').classList.contains('term')).toBe(true);
        expect(document.getElementById('vam').getAttribute('role')).toBe('button');
        expect(document.querySelector('#btn .term')).toBeNull();
    });

    test('a tap opens the explanation, without reaching the card; a second tap or a tap elsewhere closes it', () => {
        const cardClicks = [];
        document.getElementById('card').addEventListener('click', () => cardClicks.push(1));
        const tss = document.querySelector('[data-term="tss"]');
        tss.click();
        const tip = document.querySelector('.term-tip');
        expect(tip.hidden).toBe(false);
        expect(tip.textContent).toMatch(/Training Stress Score/);
        expect(tip.textContent).toMatch(/An hour flat out at FTP is 100/);
        expect(tss.getAttribute('aria-expanded')).toBe('true');
        expect(cardClicks).toEqual([]);
        tss.click();
        expect(tip.hidden).toBe(true);
        document.querySelector('[data-term="if"]').click();
        expect(tip.textContent).toMatch(/Intensity Factor/);
        document.querySelector('.facts dd').click();
        expect(tip.hidden).toBe(true);
        expect(cardClicks).toEqual([1]);
    });

    test('Enter opens it, Escape closes it and returns focus', () => {
        const iff = document.querySelector('[data-term="if"]');
        iff.focus();
        iff.dispatchEvent(new KeyboardEvent('keydown', {key: 'Enter', bubbles: true}));
        expect(tips.isOpen()).toBe(true);
        document.dispatchEvent(new KeyboardEvent('keydown', {key: 'Escape', bubbles: true}));
        expect(tips.isOpen()).toBe(false);
        expect(document.activeElement).toBe(iff);
    });

    test('labels drawn later are tagged too', async () => {
        const more = document.createElement('dl');
        more.innerHTML = '<div><dt>Fitness</dt><dd>62</dd></div><div><dt>Form</dt><dd>-8</dd></div>';
        document.body.append(more);
        await flush();
        expect([...more.querySelectorAll('.term')].map(e => e.dataset.term)).toEqual(['fitness', 'form']);
    });

    test('tagging twice changes nothing', () => {
        tagTerms(document);
        tagTerms(document);
        expect(document.querySelectorAll('.facts dt button')).toHaveLength(2);
    });
});
