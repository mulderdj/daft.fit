/**
 * @jest-environment jsdom
 */
// Signing in on a shared device: an account never takes over the rides and
// settings of a rider that belongs to another account, also after sign-out.
import { riders } from '../../src/riders.js';

const acc = id => ({accountId: id, username: id, role: 'rider', token: `t-${id}`});

describe('where an account lands when it signs in', () => {
    const cur = () => riders.current();

    test('a rider nobody owns yet becomes the first account\'s', () => {
        expect(riders.placeAccount('djm')).toEqual({use: cur()});
        riders.linkAccount(cur().id, acc('djm'));
        expect(cur().owner).toBe('djm');
    });

    test('signed out, another account gets a rider of its own, not the data left behind', () => {
        riders.unlinkAccount(cur().id);
        expect(cur().owner).toBe('djm');                 // the data stays djm's
        expect(riders.placeAccount('coach')).toEqual({add: true});
    });

    test('the owner signing in again gets their rider back, also from another rider', () => {
        expect(riders.placeAccount('djm')).toEqual({use: cur()});
        const other = riders.add('Coach');
        riders.linkAccount(other.id, acc('coach'));
        expect(riders.find(other.id).owner).toBe('coach');
        expect(riders.placeAccount('coach')).toEqual({switchTo: riders.find(other.id)});
        // djm's own rider is current and signed out: djm lands there, not in a new one
        expect(riders.placeAccount('djm')).toEqual({use: cur()});
    });

    test('a rider linked to someone else: a new rider for the account', () => {
        riders.linkAccount(cur().id, acc('djm'));
        expect(riders.placeAccount('stranger')).toEqual({add: true});
    });

    test('relinking keeps the first owner', () => {
        riders.linkAccount(cur().id, acc('djm'));
        expect(cur().owner).toBe('djm');
    });
});
