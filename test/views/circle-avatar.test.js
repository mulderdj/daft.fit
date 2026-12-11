/**
 * @jest-environment jsdom
 */
// The rider's photo in their circles: sent when set, taken away when removed or switched off.
const mockSetProfile = jest.fn(async () => 1);
let mockAvatar = null;
jest.mock('../../src/daft-backend/index.js', () => ({shareCircles: {setProfile: (...a) => mockSetProfile(...a)}}));
jest.mock('../../src/riders.js', () => ({riders: {current: () => ({id: 'r1', name: 'Ann', avatar: mockAvatar}), key: k => `r1:${k}`}}));

import { sharesAvatar, setSharesAvatar, syncCircleAvatar } from '../../src/views/circle-avatar.js';

const PHOTO = `data:image/jpeg;base64,${'A'.repeat(400)}`;
beforeEach(() => { localStorage.clear(); mockSetProfile.mockClear(); mockAvatar = null; });

test('on by default: the photo goes; no photo, or the switch off, takes it away', async () => {
    expect(sharesAvatar()).toBe(true);
    mockAvatar = PHOTO;
    await syncCircleAvatar();
    expect(mockSetProfile).toHaveBeenLastCalledWith(PHOTO);
    await setSharesAvatar(false);
    expect(sharesAvatar()).toBe(false);
    expect(mockSetProfile).toHaveBeenLastCalledWith(null);
    await setSharesAvatar(true);
    mockAvatar = null;
    await syncCircleAvatar();
    expect(mockSetProfile).toHaveBeenLastCalledWith(null);
});

test('a photo the app cannot use is not sent; a failure is only logged', async () => {
    mockAvatar = 'javascript:alert(1)';
    await syncCircleAvatar();
    expect(mockSetProfile).toHaveBeenLastCalledWith(null);
    const warn = jest.spyOn(console, 'warn').mockImplementation(() => {});
    mockSetProfile.mockRejectedValueOnce(new Error('offline'));
    await expect(syncCircleAvatar()).resolves.toBeUndefined();
    expect(warn).toHaveBeenCalled();
    warn.mockRestore();
});
