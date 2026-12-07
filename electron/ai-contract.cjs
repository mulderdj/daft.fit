//
// What an AI app may ask DAFT.fit for, and what may come back. Shared by the
// desktop app's main process (ai-bridge.cjs, which enforces it) and the MCP
// server (server/mcp), so both know the same tools.
//
//   SCOPES   read: training; health: health data; plan: change the plan
//   TOOLS    the scope each tool needs; a tool that isn't here doesn't exist
//   OUTPUT   per tool, the fields that may leave the app. Everything else is
//            dropped (allow), however it got into the answer
//
// assertNoSecrets is the second net, the same rules as the one that guards
// phone sync (src/daft-protocol/device-sync.ts; test/daft-ai-access.spec.mjs
// keeps the two equal).
//

const SCOPES = Object.freeze(['read', 'health', 'plan']);

const TOOLS = Object.freeze({
    get_athlete: 'read',
    list_rides: 'read',
    get_ride_analysis: 'read',
    get_form: 'read',
    get_progress: 'read',
    get_plan: 'read',
    list_workouts: 'read',
    get_health: 'health',
    plan_workout: 'plan',
    move_planned: 'plan',
    remove_planned: 'plan',
    propose_plan: 'plan',
    apply_plan: 'plan',
});

const ERRORS = Object.freeze({
    'bad-request': 'DAFT.fit did not understand this request.',
    'bad-key': 'This AI access key is not valid (any more). Create one in DAFT.fit: Account, AI access.',
    'no-health': 'This key may not read health data. The rider can create a key with health data allowed in DAFT.fit: Account, AI access.',
    'no-plan': 'This key may not plan or change workouts. The rider can create a key that may change the plan in DAFT.fit: Account, AI access.',
    'no-read': 'This key may not read training. The rider can create another key in DAFT.fit: Account, AI access.',
    'not-ready': 'DAFT.fit is still starting. Try again in a few seconds.',
    'other-rider': 'This key belongs to another athlete than the one open in DAFT.fit. Open that athlete in the app first.',
    'busy': 'DAFT.fit is busy with other requests. Try again in a moment.',
    'timeout': 'DAFT.fit took too long to answer. Try again, or ask for a shorter period.',
    'too-large': 'The answer is too large. Ask for a shorter period.',
    'refused': 'DAFT.fit held this answer back: it contains something that looks like a key or password.',
    'failed': 'Something went wrong in DAFT.fit.',
});

// --- the allowlist -------------------------------------------------------------
//
// A shape: V (one plain value), {field: shape}, [shape] (a list), map(shape)
// (free keys, e.g. durations) or health(shape), which needs the health scope.

const V = Object.freeze({kind: 'value'});
const map = of => ({kind: 'map', of});
const health = of => ({kind: 'health', of});

const isObject = v => typeof v === 'object' && v !== null && !Array.isArray(v);
const own = (o, k) => Object.prototype.hasOwnProperty.call(o, k);
const MAP_KEY = /^[A-Za-z0-9][A-Za-z0-9_.: -]{0,39}$/;

/** the parts of value the shape names; undefined when nothing is left */
function allow(shape, value, scopes = []) {
    if(value === undefined || shape === undefined) return undefined;
    if(shape.kind === 'health') return scopes.includes('health') ? allow(shape.of, value, scopes) : undefined;
    if(value === null) return null;
    if(shape.kind === 'value') {
        if(typeof value === 'number') return Number.isFinite(value) ? value : null;
        return typeof value === 'string' || typeof value === 'boolean' ? value : undefined;
    }
    if(Array.isArray(shape)) {
        return Array.isArray(value) ? value.map(v => allow(shape[0], v, scopes)).filter(v => v !== undefined) : undefined;
    }
    if(!isObject(value)) return undefined;
    const out = {};
    const keys = shape.kind === 'map' ? Object.keys(value).filter(k => MAP_KEY.test(k)) : Object.keys(shape);
    for(const k of keys) {
        if(!own(value, k)) continue;
        const v = allow(shape.kind === 'map' ? shape.of : shape[k], value[k], scopes);
        if(v !== undefined) out[k] = v;
    }
    return out;
}

// --- nothing that looks like a key -----------------------------------------------

const SECRET_KEY_NAME = /secret|private|privkey|nsec|ncryptsec|seed|mnemonic|password|passphrase|api[-_ ]?key|token|bearer|authorization|credential/i;
// text of a file in base64url must never match by chance, so short patterns need a boundary it has not
const SECRET_VALUE = /(?:nsec1|ncryptsec1)[02-9ac-hj-np-z]{50,}|^\s*(?:nsec1|ncryptsec1)[02-9ac-hj-np-z]+\s*$|(?:^|[^a-z0-9_-])(?:bearer\s+[a-z0-9._~+/=-]{16,}|dft_[a-z0-9_-]{43})/i;
const MAX_DEPTH = 12;

function assertNoSecrets(value, depth = 0) {
    const refuse = () => { throw Object.assign(new Error(ERRORS.refused), {code: 'refused'}); };
    if(depth > MAX_DEPTH) refuse();
    if(typeof value === 'string') { if(SECRET_VALUE.test(value)) refuse(); return; }
    if(Array.isArray(value)) { for(const v of value) assertNoSecrets(v, depth + 1); return; }
    if(isObject(value)) {
        for(const [k, v] of Object.entries(value)) {
            if(SECRET_KEY_NAME.test(k) || SECRET_VALUE.test(k)) refuse();
            assertNoSecrets(v, depth + 1);
        }
    }
}

// filled in as the tools are built: a tool without a shape answers nothing
const OUTPUT = Object.freeze({});

module.exports = { SCOPES, TOOLS, ERRORS, OUTPUT, V, map, health, allow, assertNoSecrets };
