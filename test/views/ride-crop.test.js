/**
 * @jest-environment jsdom
 */
// Crop activity: two sliders over the activity; Crop sends the window, Undo the recording back.
import { setLocale } from '../../src/i18n/index.js';
import '../../src/views/analysis/ride-crop.js';

const START = Date.UTC(2026, 11, 1, 8);
const samples = Array.from({length: 2401}, (_, t) => ({t, speed: t < 1200 ? 3 : 0, distance: Math.min(t, 1200) * 3, power: null}));
const tick = () => new Promise(r => setTimeout(r, 0));

function mount(cropped = null) {
    const crop = jest.fn(async () => {}), uncrop = jest.fn(async () => {});
    const el = document.createElement('ride-crop');
    document.body.append(el);
    el.setup({samples, start: START, cropped, crop, uncrop});
    return {el, crop, uncrop};
}
const slide = (el, name, value) => {
    const input = el.querySelector(`[name="${name}"]`);
    input.value = String(value);
    input.dispatchEvent(new Event('input', {bubbles: true}));
};

beforeEach(() => { document.body.innerHTML = ''; setLocale('en'); });

test('the sliders set the window, the figures follow, Crop sends it as times', async () => {
    const {el, crop} = mount();
    expect(el.querySelector('[data-crop="save"]').disabled).toBe(true);   // nothing cut yet
    expect(el.querySelector('[data-crop="undo"]')).toBeNull();
    slide(el, 'cropFrom', 60);
    slide(el, 'cropTo', 1200);
    expect(el.querySelector('[data-crop-info]').textContent).toBe('Keeps 19:00 (from 1:00 to 20:00) · 3.42 km');
    expect(Number(el.querySelector('[data-crop-keep]').getAttribute('width'))).toBeCloseTo(300 * 1140 / 2400, 0);
    const done = jest.fn();
    el.addEventListener('ride-crop:done', e => done(e.detail));
    el.querySelector('[data-crop="save"]').click();
    await tick();
    expect(crop).toHaveBeenCalledWith(START + 60_000, START + 1_200_000);
    expect(done).toHaveBeenCalledWith({act: 'save'});
});

test('the start never passes the end: at least a minute is kept', () => {
    const {el} = mount();
    slide(el, 'cropTo', 600);
    slide(el, 'cropFrom', 590);
    expect(Number(el.querySelector('[name="cropFrom"]').value)).toBe(590);
    expect(Number(el.querySelector('[name="cropTo"]').value)).toBe(650);
});

test('a cropped activity says so and can be undone; a failure is shown, not thrown', async () => {
    const {el, uncrop} = mount({fromMs: START, toMs: START + 1_200_000});
    expect(el.textContent).toContain('This activity was cropped');
    el.querySelector('[data-crop="undo"]').click();
    await tick();
    expect(uncrop).toHaveBeenCalled();
    uncrop.mockRejectedValueOnce(new Error('No file here'));
    el.querySelector('[data-crop="undo"]').click();
    await tick();
    expect(el.querySelector('[data-crop-msg]').textContent).toBe('No file here');
});

test('fr and nl have every label', () => {
    for(const lang of ['fr', 'nl']) {
        setLocale(lang);
        document.body.innerHTML = '';
        expect(mount().el.textContent).not.toMatch(/rcrop\./);
    }
});
