/**
 * @jest-environment jsdom
 */
test('a saved account link and its session token are dropped from the registry', () => {
    localStorage.setItem('auuki:riders', JSON.stringify({current: 'default', riders: [
        {id: 'default', name: 'Athlete 1', owner: 'a1', account: {accountId: 'a1', token: 'secret-token'}}]}));
    const { riders } = require('../src/riders.js');
    expect(riders.current()).toEqual({id: 'default', name: 'Athlete 1'});
    expect(localStorage.getItem('auuki:riders')).not.toContain('secret-token');
});
