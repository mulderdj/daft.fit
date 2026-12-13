const { parseDeepLink, receiveDeepLink, takePendingDeepLink, MAX_DEEP_LINK } = require('../../src/daft-backend/deep-links.js');

describe('deep links', () => {
    test('accepts known hosts and normalises them', () => {
        expect(parseDeepLink('daftfit://circle?x=1')).toEqual({ kind: 'circle', url: 'daftfit://circle?x=1' });
        expect(parseDeepLink('DAFTFIT://PAIR?a=b').kind).toBe('pair');
        expect(parseDeepLink('daftfit://cp?a=b').kind).toBe('challenge');
        expect(parseDeepLink('daftfit://club?a=b').kind).toBe('challenge');
    });
    test.each([
        ['http://circle?x=1'], ['daftfit://evil?x=1'], ['daftfit://circle'], ['daftfit://circle?'],
        ['daftfit://circle?a b'], ['daftfit://circle?a\nb'], [`daftfit://circle?${'a'.repeat(MAX_DEEP_LINK)}`],
        [42], [null], ['daftfit://?x=1'],
    ])('rejects %p', (raw) => { expect(parseDeepLink(raw)).toBeNull(); });

    test('receive stashes once and never auto-acts', () => {
        expect(receiveDeepLink('bad')).toBeNull();
        expect(takePendingDeepLink('circle')).toBeNull();
        receiveDeepLink('daftfit://circle?x=1');
        expect(takePendingDeepLink('circle')).toBe('daftfit://circle?x=1');
        expect(takePendingDeepLink('circle')).toBeNull();
    });
});
