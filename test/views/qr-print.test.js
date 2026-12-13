/**
 * @jest-environment jsdom
 */
const mockSave = jest.fn(async () => {});
jest.mock('../../src/file.js', () => ({ fileHandler: { save: (...a) => mockSave(...a) } }));
const { printQrElement, exportQrSvg } = require('../../src/views/qr-print.js');

const qr = () => {
    document.body.innerHTML = '<div class="ch-qr"><div class="ch-qr__code"><svg xmlns="http://www.w3.org/2000/svg"></svg></div><b>My Club</b></div>';
    return document.querySelector('.ch-qr');
};

describe('qr print/export', () => {
    test('print builds an in-page sheet, no popups, cleans up on afterprint', () => {
        const open = jest.spyOn(window, 'open');
        expect(printQrElement(qr(), 'My Club')).toBe(true);
        expect(document.querySelector('.daft-print-qr svg')).not.toBeNull();
        expect(document.body.classList.contains('is-printing-qr')).toBe(true);
        window.dispatchEvent(new Event('afterprint'));
        expect(document.querySelector('.daft-print-qr')).toBeNull();
        expect(document.body.classList.contains('is-printing-qr')).toBe(false);
        expect(open).not.toHaveBeenCalled();
    });
    test('print without an svg is a no-op', () => {
        document.body.innerHTML = '<div class="ch-qr"></div>';
        expect(printQrElement(document.querySelector('.ch-qr'), 'x')).toBe(false);
    });
    test('export saves an svg blob', async () => {
        await exportQrSvg(qr(), 'My Club');
        expect(mockSave).toHaveBeenCalledTimes(1);
        expect(mockSave.mock.calls[0][2]).toBe('image/svg+xml');
        expect(mockSave.mock.calls[0][1]).toMatch(/\.svg$/);
    });
});
