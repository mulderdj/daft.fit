//
// AI access keys: who may ask the desktop app for training data (Account, AI
// access). A key is shown once; only its SHA-256 is kept, in a file of its
// own (ai-access.json, readable by this user only), away from the page's
// storage. The key is 32 random bytes, so a plain hash is enough.
//
// Each key is for one rider and has scopes: read always; health, plan and
// notes only when the rider ticked them. Removing a key works at once.
//

const crypto = require('node:crypto');
const fs = require('node:fs');
const path = require('node:path');
const { SCOPES } = require('./ai-contract.cjs');

const KEY = /^dft_[A-Za-z0-9_-]{43}$/;
const HASH = /^[0-9a-f]{64}$/;
const MAX_KEYS = 20;                 // per rider
const USED_EVERY_MS = 60 * 1000;     // "last used" is written at most once a minute

const sha256 = text => crypto.createHash('sha256').update(text).digest();

const valid = g => typeof g?.id === 'string' && typeof g.name === 'string' && typeof g.rider === 'string' &&
    HASH.test(g.hash ?? '') && Array.isArray(g.scopes) && g.scopes.every(s => SCOPES.includes(s));

// what the page may see: never the hash
const shown = ({id, name, scopes, createdAt, lastUsedAt}) => ({id, name, scopes: [...scopes], createdAt, lastUsedAt: lastUsedAt ?? null});

function createGrants({file, now = Date.now, onChange = () => {}}) {
    let grants = [];
    try {
        const data = JSON.parse(fs.readFileSync(file, 'utf8'));
        if(Array.isArray(data?.grants)) grants = data.grants.filter(valid);
    } catch(_) {}                    // none yet, or unreadable: no access

    // on disk first, then in memory: a key that couldn't be saved doesn't exist
    function save(next) {
        fs.mkdirSync(path.dirname(file), {recursive: true});
        const tmp = `${file}.${process.pid}.${crypto.randomBytes(4).toString('hex')}.tmp`;
        try {
            fs.writeFileSync(tmp, JSON.stringify({v: 1, grants: next}, null, 2) + '\n', {mode: 0o600});
            fs.renameSync(tmp, file);
            grants = next;
        } catch(err) {
            try { fs.rmSync(tmp, {force: true}); } catch(_) {}
            throw err;
        }
    }

    return {
        count: () => grants.length,
        list: rider => grants.filter(g => g.rider === rider).map(shown),

        create({name, scopes = [], rider}) {
            const clean = String(name ?? '').replace(/[\u0000-\u001f\u007f]/g, ' ').trim().slice(0, 60);
            if(!clean) throw new Error('Give the key a name.');
            if(typeof rider !== 'string' || !rider || rider.length > 100) throw new Error('No athlete.');
            if(!Array.isArray(scopes) || !scopes.every(s => SCOPES.includes(s))) throw new Error('Unknown permission.');
            if(grants.filter(g => g.rider === rider).length >= MAX_KEYS) throw new Error(`At most ${MAX_KEYS} keys; remove one first.`);
            const token = `dft_${crypto.randomBytes(32).toString('base64url')}`;
            const grant = {
                id: crypto.randomUUID(), name: clean, rider,
                scopes: SCOPES.filter(s => s === 'read' || scopes.includes(s)),
                hash: sha256(token).toString('hex'), createdAt: now(), lastUsedAt: null,
            };
            save([...grants, grant]);
            onChange();
            return {grant: shown(grant), token};
        },

        /** @returns {boolean} whether there was such a key */
        revoke(id, rider) {
            const next = grants.filter(g => !(g.id === id && g.rider === rider));
            if(next.length === grants.length) return false;
            grants = next;           // gone now, even if the disk is full
            onChange();
            try {
                save(next);
            } catch(err) {
                console.error(':ai-grants :save', err?.message ?? err);
                throw err;
            }
            return true;
        },

        // riders removed from this computer take their keys with them
        keepRiders(ids) {
            const next = grants.filter(g => ids.includes(g.rider));
            if(next.length === grants.length) return;
            grants = next;
            onChange();
            try {
                save(next);
            } catch(err) {
                console.error(':ai-grants :save', err?.message ?? err);
                throw err;
            }
        },

        /** the grant of a key, or null */
        check(token) {
            if(typeof token !== 'string' || !KEY.test(token)) return null;
            const hash = sha256(token);
            let found = null;
            for(const g of grants) if(crypto.timingSafeEqual(Buffer.from(g.hash, 'hex'), hash)) found = g;
            return found ? {id: found.id, rider: found.rider, scopes: [...found.scopes]} : null;
        },
        has: id => grants.some(g => g.id === id),

        used(id) {
            const g = grants.find(x => x.id === id);
            if(!g || now() - (g.lastUsedAt ?? 0) < USED_EVERY_MS) return;
            try { save(grants.map(x => (x.id === id ? {...x, lastUsedAt: now()} : x))); } catch(_) {}
        },
    };
}

module.exports = { createGrants };
