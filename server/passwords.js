//
// Passwords guessed first: well-known ones of 12 characters or more, and
// the usual ways of reaching 12 (a common word with digits and a "!",
// a keyboard row, a counting run, one character over and over).
//

'use strict';

const COMMON = new Set([
    '123456789012', '1234567890123', '12345678901234', '123123123123', '111111111111', '000000000000',
    '123456123456', '121212121212', '147258369147', '123456654321', '987654321098', '012345678901',
    'qwertyuiopas', 'qwertyuiop12', 'qwertyuiop123', 'qwerty123456', '1qaz2wsx3edc', '1q2w3e4r5t6y',
    'asdfghjkl123', 'zaq12wsxcde3', 'azertyuiop12', 'qwertzuiop12', 'passwordpassword', 'password1234',
    'password12345', 'password123456', 'iloveyou1234', 'letmein12345', 'welcome12345', 'trustno1trustno1',
    'changeme1234', 'administrator', 'administrator1', 'adminadmin123', 'football1234', 'baseball1234',
    'superman1234', 'starwars1234', 'sunshine1234', 'princess1234', 'qwerty123456789', 'abcdefghijkl',
    'abc123abc123', 'mypassword123', 'secretpassword', 'thisismypassword', 'correcthorsebatterystaple',
]);

// words that, with only digits and symbols around them, make a guessed password
const WORDS = [
    'password', 'passw0rd', 'welcome', 'letmein', 'iloveyou', 'admin', 'administrator', 'qwerty', 'azerty',
    'football', 'baseball', 'soccer', 'sunshine', 'princess', 'dragon', 'monkey', 'master', 'shadow',
    'superman', 'batman', 'starwars', 'changeme', 'secret', 'trustno1', 'login', 'hello', 'freedom',
    'soigneur', 'soigneurstudio', 'cycling', 'cyclist', 'bicycle', 'running', 'garmin', 'strava', 'zwift',
];

const RUNS = [
    '01234567890123456789', '98765432109876543210', 'abcdefghijklmnopqrstuvwxyz', 'zyxwvutsrqponmlkjihgfedcba',
    'qwertyuiopasdfghjklzxcvbnm', 'azertyuiopqsdfghjklmwxcvbn', 'qwertzuiopasdfghjklyxcvbnm', '1qaz2wsx3edc4rfv5tgb6yhn',
];

/** @param {string} lower the password in lower case */
function isCommonPassword(lower) {
    if(COMMON.has(lower)) return true;
    if(new Set(lower).size <= 2) return true;                                   // aaaa…, abab…
    if(RUNS.some(r => (r + r).includes(lower))) return true;                    // a keyboard row or counting run
    const letters = lower.replace(/[^a-z0-9]/g, '');
    const word = lower.replace(/[^a-z]/g, '');
    if(WORDS.includes(word) && /^[^a-z]*[a-z]+[^a-z]*$/.test(lower)) return true;   // Password2024!, !welcome123
    // a word repeated: passwordpassword, adminadminadmin
    for(const w of WORDS) if(letters.length >= w.length * 2 && letters.replace(new RegExp(w, 'g'), '') === '') return true;
    return false;
}

module.exports = { isCommonPassword };
