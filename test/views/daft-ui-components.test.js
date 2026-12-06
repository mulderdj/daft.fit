/**
 * @jest-environment jsdom
 */
import '@daft/ui/components/metric-tile.js';
import '@daft/ui/components/stat-card.js';
import '@daft/ui/components/zone-bar.js';
import '@daft/ui/components/activity-row.js';

describe('@daft/ui Light-DOM custom elements', () => {
    beforeEach(() => {
        document.body.innerHTML = '';
    });

    describe('<df-metric-tile>', () => {
        test('renders in Light DOM with attributes and updates in-place without recreating nodes', () => {
            document.body.innerHTML = `
                <df-metric-tile
                    label="Normalized Power"
                    value="268"
                    unit="W"
                    delta="+14 W"
                    tone="good"
                    accent="--zone-4"
                ></df-metric-tile>
            `;
            const el = document.querySelector('df-metric-tile');
            expect(el.shadowRoot).toBeNull();
            expect(el.classList.contains('df-card')).toBe(true);
            expect(el.classList.contains('df-metric-tile')).toBe(true);

            const valueNode = el.querySelector('.df-metric-tile__value');
            expect(el.querySelector('.df-metric-tile__label').textContent).toBe('Normalized Power');
            expect(valueNode.textContent).toBe('268');
            expect(el.querySelector('.df-metric-tile__unit').textContent).toBe('W');

            const deltaNode = el.querySelector('.df-metric-tile__delta');
            expect(deltaNode.textContent).toBe('+14 W');
            expect(deltaNode.dataset.tone).toBe('good');
            expect(el.style.getPropertyValue('--df-metric-accent')).toBe('var(--zone-4)');
            expect(el.dataset.accent).toBe('true');

            // Update via properties and verify DOM node identity is preserved
            el.value = '275';
            el.tone = 'warn';
            el.accent = '#ff0000';
            expect(el.querySelector('.df-metric-tile__value')).toBe(valueNode);
            expect(valueNode.textContent).toBe('275');
            expect(deltaNode.dataset.tone).toBe('warn');
            expect(el.style.getPropertyValue('--df-metric-accent')).toBe('#ff0000');
        });

        test('renders fallback dash and hides empty optional fields', () => {
            const el = document.createElement('df-metric-tile');
            document.body.append(el);

            expect(el.querySelector('.df-metric-tile__value').textContent).toBe('—');
            expect(el.querySelector('.df-metric-tile__label').hidden).toBe(true);
            expect(el.querySelector('.df-metric-tile__unit').hidden).toBe(true);
            expect(el.querySelector('.df-metric-tile__delta').hidden).toBe(true);
        });
    });

    describe('<df-stat-card>', () => {
        test('renders heading, subtitle, and programmatic items into .df-stat-grid', () => {
            const el = document.createElement('df-stat-card');
            el.heading = 'This week';
            el.subtitle = 'Last 7 days';
            el.items = [
                { label: 'Hours', value: '8.5', unit: 'h', hint: '+1.2h vs last week' },
                { label: 'TSS', value: '482' },
            ];
            document.body.append(el);

            expect(el.shadowRoot).toBeNull();
            expect(el.classList.contains('df-card')).toBe(true);
            expect(el.classList.contains('df-stat-card')).toBe(true);
            expect(el.querySelector('.df-card__title').textContent).toBe('This week');
            expect(el.querySelector('.df-card__note').textContent).toBe('Last 7 days');

            const rows = el.querySelectorAll('dl.df-stat-grid > div');
            expect(rows).toHaveLength(2);
            expect(rows[0].querySelector('dt').textContent).toBe('Hours');
            expect(rows[0].querySelector('dd').textContent).toBe('8.5 h');
            expect(rows[0].querySelector('.df-stat-card__hint').textContent).toBe('+1.2h vs last week');
            expect(rows[1].querySelector('dt').textContent).toBe('TSS');
            expect(rows[1].querySelector('dd').textContent).toBe('482');
        });

        test('upgrades declarative <df-stat> children and preserves existing <dl> markup', () => {
            document.body.innerHTML = `
                <df-stat-card heading="Model">
                    <df-stat label="CP" value="310" unit="W"></df-stat>
                    <df-stat label="W'" value="18.4" unit="kJ"></df-stat>
                </df-stat-card>
            `;
            const card = document.querySelector('df-stat-card');
            expect(card.querySelectorAll('df-stat')).toHaveLength(0);
            expect(card.querySelectorAll('dl.df-stat-grid > div')).toHaveLength(2);
            expect(card.querySelector('dl.df-stat-grid dd').textContent).toBe('310 W');

            // Existing <dl> is enhanced without clobbering
            document.body.innerHTML = `
                <df-stat-card heading="Custom">
                    <dl><div><dt>FTP</dt><dd>300</dd></div></dl>
                </df-stat-card>
            `;
            const custom = document.querySelector('df-stat-card');
            const dl = custom.querySelector('dl');
            expect(dl.classList.contains('df-stat-grid')).toBe(true);
            expect(dl.querySelector('dd').textContent).toBe('300');
        });
    });

    describe('<df-zone-bar>', () => {
        test('renders proportional Z1-Z7 segments, aria-label, legend, and compact mode', () => {
            document.body.innerHTML = `
                <df-zone-bar zones="[600, 1200, 600, 0, 0, 0, 0]" show-labels compact></df-zone-bar>
            `;
            const el = document.querySelector('df-zone-bar');
            expect(el.shadowRoot).toBeNull();
            expect(el.classList.contains('df-zone-bar')).toBe(true);
            expect(el.classList.contains('df-zone-bar--compact')).toBe(true);

            const track = el.querySelector('.df-zone-bar__track');
            expect(track.getAttribute('role')).toBe('img');
            expect(track.getAttribute('aria-label')).toBe('Power zones: Z1 25%, Z2 50%, Z3 25%');

            const segs = el.querySelectorAll('.df-zone-bar__segment');
            expect(segs).toHaveLength(3);
            expect(segs[0].dataset.zone).toBe('1');
            expect(segs[0].style.flexGrow).toBe('600');
            expect(segs[1].dataset.zone).toBe('2');
            expect(segs[1].style.flexGrow).toBe('1200');

            const legendItems = el.querySelectorAll('.df-zone-bar__item');
            expect(legendItems).toHaveLength(3);
            expect(legendItems[1].textContent).toBe('Z2 50%');

            // Property update clears legend when showLabels = false
            el.showLabels = false;
            el.zones = [0, 0, 0];
            expect(el.querySelector('.df-zone-bar__legend').hidden).toBe(true);
            expect(track.getAttribute('aria-label')).toBe('No zone data');
        });
    });

    describe('<df-activity-row>', () => {
        test('renders metadata, tabular metrics, inline zone bar, and keyboard/click selection', () => {
            document.body.innerHTML = `
                <df-activity-row
                    title="Morning Threshold"
                    date="2026-12-05"
                    sport="Cycling"
                    distance="54.2 km"
                    duration="1h 32m"
                    load="98 TSS"
                    zones="[300, 1200, 900, 600]"
                    selected
                ></df-activity-row>
            `;
            const el = document.querySelector('df-activity-row');
            expect(el.shadowRoot).toBeNull();
            expect(el.classList.contains('df-card')).toBe(true);
            expect(el.classList.contains('df-activity-row')).toBe(true);
            expect(el.getAttribute('role')).toBe('button');
            expect(el.getAttribute('tabindex')).toBe('0');
            expect(el.getAttribute('aria-pressed')).toBe('true');

            expect(el.querySelector('.df-activity-row__title').textContent).toBe('Morning Threshold');
            expect(el.querySelector('.df-activity-row__sub').textContent).toBe('2026-12-05 · Cycling');

            const metrics = [...el.querySelectorAll('.df-activity-row__metric')].map((n) => n.textContent);
            expect(metrics).toEqual(['54.2 km', '1h 32m', '98 TSS']);

            const zoneBar = el.querySelector('df-zone-bar');
            expect(zoneBar.hidden).toBe(false);
            expect(zoneBar.hasAttribute('compact')).toBe(true);

            let selectedCount = 0;
            el.addEventListener('df-select', () => { selectedCount += 1; });
            el.click();
            el.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', bubbles: true }));
            el.dispatchEvent(new KeyboardEvent('keydown', { key: ' ', bubbles: true }));
            expect(selectedCount).toBe(3);

            el.selected = false;
            expect(el.getAttribute('aria-pressed')).toBe('false');
        });

        test('projects Light-DOM header, footer, and aside slots without clobbering them', () => {
            document.body.innerHTML = `
                <df-activity-row title="Tempo" duration="1h 10m" load="80 TSS" zones="[300, 1200]">
                    <span class="custom-head" data-slot="header">Rider A</span>
                    <div class="custom-foot" data-slot="footer">Latest note</div>
                    <div class="custom-aside" data-slot="aside">Thumb</div>
                </df-activity-row>
            `;
            const el = document.querySelector('df-activity-row');
            expect(el.querySelector('.df-activity-row__body > .custom-head').textContent).toBe('Rider A');
            expect(el.querySelector('.df-activity-row__body > .custom-foot').textContent).toBe('Latest note');
            expect(el.querySelector('.df-activity-row__content > .custom-aside').textContent).toBe('Thumb');
            expect(el.querySelector(':scope > df-zone-bar.df-activity-row__zones')).not.toBeNull();
        });
    });
});
