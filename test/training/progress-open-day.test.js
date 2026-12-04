/**
 * @jest-environment jsdom
 */
import './browser-stubs.js';
import './fake-idb.js';
import '../../src/views/training/training-page.js';

test('Progress has a day dialog, so "Open day" on a chart opens it', () => {
    document.body.innerHTML = '<training-page view="progress"></training-page>';
    const page = document.querySelector('training-page');
    const dialog = page.querySelector('day-dialog');
    expect(dialog).not.toBeNull();
    const opened = [];
    dialog.open = (day) => opened.push(day);
    page.querySelector('.training > *').dispatchEvent(new CustomEvent('day-open', {bubbles: true, detail: {day: '2026-11-20'}}));
    expect(opened).toEqual(['2026-11-20']);
});
