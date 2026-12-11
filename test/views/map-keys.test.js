// Each keyed map provider has its own key; an old shared key still serves them all.
import { mapKeyFor, withMapKey } from '../../src/views/charts/map-keys.js';

test('an old single key serves every keyed provider, not the free ones', () => {
    expect(mapKeyFor('abc', 'maptiler')).toBe('abc');
    expect(mapKeyFor('abc', 'mapy')).toBe('abc');
    expect(mapKeyFor('abc', 'vector')).toBe('');
    expect(mapKeyFor('', 'maptiler')).toBe('');
});

test('a key set for one provider stays its own', () => {
    let raw = withMapKey('', 'mapy', 'MAPY');
    raw = withMapKey(raw, 'maptiler', ' MT ');
    expect(mapKeyFor(raw, 'mapy')).toBe('MAPY');
    expect(mapKeyFor(raw, 'maptiler')).toBe('MT');
    expect(mapKeyFor(raw, 'thunderforest')).toBe('');
    raw = withMapKey('old', 'maptiler', 'MT');
    expect(mapKeyFor(raw, 'maptiler')).toBe('MT');
    expect(mapKeyFor(raw, 'mapy')).toBe('old');
});

test('clearing one key leaves the others, and the old key does not come back to it', () => {
    const raw = withMapKey('old', 'maptiler', '');
    expect(mapKeyFor(raw, 'maptiler')).toBe('');
    expect(mapKeyFor(raw, 'mapy')).toBe('old');
    expect(withMapKey(withMapKey('', 'mapy', 'x'), 'mapy', '')).toBe('');
    expect(raw.length).toBeLessThan(512);
});
