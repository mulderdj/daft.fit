/**
 * @jest-environment jsdom
 */
// Theme colours are read once a frame; an element that sets the colour itself is always read.
import { chartColor } from '../../../src/views/charts/chart-color.js';

const frame = () => new Promise((r) => requestAnimationFrame(() => r()));

// jsdom doesn't pass custom properties down: the nearest inline one, as a browser would
const inherited = (el) => ({
  getPropertyValue: (name) => {
    for (let e = el; e; e = e.parentElement) {
      const m = (e.getAttribute('style') ?? '').match(new RegExp(`${name}:([^;]*)`));
      if (m) return m[1];
    }
    return '';
  },
});

let spy;
beforeEach(() => {
  document.body.innerHTML = '<div id="a"><span id="b"></span></div>';
  document.body.setAttribute('style', '--chart-line: rgb(255, 0, 0)');
  spy = jest.spyOn(window, 'getComputedStyle').mockImplementation(inherited);
});
afterEach(async () => { spy.mockRestore(); await frame(); });

test('the same value within a frame, read again the next frame', async () => {
  const el = document.getElementById('b');
  expect(chartColor(el, '--line')).toBe('rgb(255, 0, 0)');
  document.body.setAttribute('style', '--chart-line: rgb(0, 0, 255)');
  expect(chartColor(el, '--line')).toBe('rgb(255, 0, 0)');
  expect(chartColor(document.getElementById('a'), '--line')).toBe('rgb(255, 0, 0)');
  expect(spy).toHaveBeenCalledTimes(1);
  await frame();
  expect(chartColor(el, '--line')).toBe('rgb(0, 0, 255)');
  expect(spy).toHaveBeenCalledTimes(2);
});

test('a theme switch within the frame (class or palette on the body) is read again', () => {
  const el = document.getElementById('b');
  document.body.className = 'dark-theme';
  expect(chartColor(el, '--line')).toBe('rgb(255, 0, 0)');
  document.body.setAttribute('style', '--chart-line: rgb(0, 0, 255)');
  document.body.className = 'white-theme';
  expect(chartColor(el, '--line')).toBe('rgb(0, 0, 255)');
  document.body.setAttribute('style', '--chart-line: rgb(0, 128, 0)');
  document.body.setAttribute('data-palette', 'forest');
  expect(chartColor(el, '--line')).toBe('rgb(0, 128, 0)');
  expect(chartColor(el, '--line')).toBe('rgb(0, 128, 0)');
  expect(spy).toHaveBeenCalledTimes(3);
  document.body.className = '';
  document.body.removeAttribute('data-palette');
});

test('an element that sets the colour itself (or a parent on the way) is read every time', () => {
  const a = document.getElementById('a');
  const b = document.getElementById('b');
  a.setAttribute('style', '--chart-line: rgb(0, 128, 0)');
  expect(chartColor(b, '--line')).toBe('rgb(0, 128, 0)');
  a.setAttribute('style', '--chart-line: rgb(0, 0, 0)');
  expect(chartColor(b, '--line')).toBe('rgb(0, 0, 0)');
  expect(spy).toHaveBeenCalledTimes(2);
  // another colour on that element doesn't stop the memo for this one
  expect(chartColor(b, '--grid', '#123')).toBe('#123');
  expect(chartColor(b, '--grid', '#123')).toBe('#123');
  expect(spy).toHaveBeenCalledTimes(3);
});

test('an element not in the page is read every time', () => {
  const loose = document.createElement('div');
  chartColor(loose, '--line');
  chartColor(loose, '--line');
  expect(spy).toHaveBeenCalledTimes(2);
});
