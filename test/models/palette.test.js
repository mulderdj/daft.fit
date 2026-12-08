/**
 * @jest-environment jsdom
 */

import { models } from '../../src/models/models.js';
import { applyPalette, applyThemeMode } from '../../src/views/data-views.js';

describe('Palette model and theme application', () => {
    let meta;

    beforeEach(() => {
        localStorage.clear();
        document.body.className = 'dark-theme';
        delete document.body.dataset.palette;
        document.head.innerHTML = '';
        meta = document.createElement('meta');
        meta.setAttribute('name', 'theme-color');
        meta.setAttribute('content', '#151B23');
        document.head.appendChild(meta);
        models.palette.set(models.palette.default);
    });

    test('validates, labels, switches, and persists palette in localStorage', () => {
        expect(models.palette.default).toBe('default');
        expect(models.palette.isValid('default')).toBe(true);
        expect(models.palette.isValid('slate')).toBe(true);
        expect(models.palette.isValid('abricot')).toBe(true);
        expect(models.palette.isValid('carbon')).toBe(true);
        expect(models.palette.isValid('forest')).toBe(true);
        expect(models.palette.isValid('cobalt')).toBe(true);
        expect(models.palette.isValid('crimson')).toBe(true);
        expect(models.palette.isValid('sunburst')).toBe(true);
        expect(models.palette.isValid('glacier')).toBe(true);
        expect(models.palette.isValid('unknown')).toBe(false);

        expect(models.palette.label('default')).toBe('DAFT.fit');
        expect(models.palette.label('slate')).toBe('Slate');
        expect(models.palette.label('abricot')).toBe('Abricot Siena');
        expect(models.palette.label('carbon')).toBe('Carbon Volt');
        expect(models.palette.label('forest')).toBe('Alpine Forest');
        expect(models.palette.label('cobalt')).toBe('Midnight Cobalt');
        expect(models.palette.label('crimson')).toBe('Velodrome Crimson');
        expect(models.palette.label('sunburst')).toBe('Sunburst');
        expect(models.palette.label('glacier')).toBe('Glacier');
        expect(models.palette.label('other')).toBe('DAFT.fit');

        expect(models.palette.switch('default')).toBe('slate');
        expect(models.palette.switch('slate')).toBe('abricot');
        expect(models.palette.switch('abricot')).toBe('carbon');
        expect(models.palette.switch('carbon')).toBe('forest');
        expect(models.palette.switch('forest')).toBe('cobalt');
        expect(models.palette.switch('cobalt')).toBe('crimson');
        expect(models.palette.switch('crimson')).toBe('sunburst');
        expect(models.palette.switch('sunburst')).toBe('glacier');
        expect(models.palette.switch('glacier')).toBe('material');
        expect(models.palette.switch('material')).toBe('default');
        expect(models.palette.switch('bad')).toBe('default');

        models.palette.backup('abricot');
        expect(models.palette.restore()).toBe('abricot');

        models.palette.backup('carbon');
        expect(models.palette.restore()).toBe('carbon');

        models.palette.backup('default');
        expect(models.palette.restore()).toBe('default');
    });

    test('applyPalette toggles data-palette and updates meta theme-color for dark and light modes', () => {
        applyPalette('abricot');
        expect(document.body.dataset.palette).toBe('abricot');
        expect(meta.getAttribute('content')).toBe('#17120F');

        applyThemeMode('WHITE');
        expect(document.body.className).toBe('white-theme');
        expect(meta.getAttribute('content')).toBe('#FAF7F2');

        applyPalette('carbon');
        expect(document.body.dataset.palette).toBe('carbon');
        expect(meta.getAttribute('content')).toBe('#F0F3F0');

        applyThemeMode('DARK');
        expect(document.body.className).toBe('dark-theme');
        expect(meta.getAttribute('content')).toBe('#090A0B');

        applyPalette('forest');
        expect(meta.getAttribute('content')).toBe('#0D1411');

        applyPalette('cobalt');
        expect(meta.getAttribute('content')).toBe('#0E1019');

        applyPalette('crimson');
        expect(meta.getAttribute('content')).toBe('#130F11');

        applyPalette('sunburst');
        expect(meta.getAttribute('content')).toBe('#120F0B');

        applyPalette('glacier');
        expect(meta.getAttribute('content')).toBe('#0A1017');

        applyPalette('default');
        expect(document.body.dataset.palette).toBeUndefined();
        expect(meta.getAttribute('content')).toBe('#101112');

        applyPalette('slate');
        expect(document.body.dataset.palette).toBe('slate');
        expect(meta.getAttribute('content')).toBe('#151B23');

        // outdoor: each palette uses its AAA high-contrast outdoor background
        applyThemeMode('OUTDOOR');
        expect(document.body.className).toBe('outdoor-theme');
        expect(meta.getAttribute('content')).toBe('#E6EBF0');
        applyPalette('sunburst');
        expect(meta.getAttribute('content')).toBe('#F5EFE6');
        applyPalette('glacier');
        expect(meta.getAttribute('content')).toBe('#E6EFF8');
        applyPalette('default');
        expect(meta.getAttribute('content')).toBe('#E9EBED');
        applyThemeMode('DARK');
    });
});
