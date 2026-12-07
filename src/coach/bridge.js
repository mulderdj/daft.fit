// @ts-check
//
// The page's side of AI access (electron/ai-bridge.cjs): the main process has
// checked the key and its scopes; this runs the tool for the rider the key is
// for, and sends back the result or a message for the AI app.
//
// Nothing here can read a key: the tools get their data from history and the
// profile (coach/wiring.js), never from the key vault or the connectors.
//

import { assertNoSecrets } from '../daft-protocol/device-sync.js';

/** a message the AI app may read, e.g. "No ride with id …" */
class CoachError extends Error {}

/**
 * @param {{
 *   tools: Record<string, (args: any, ctx: {scopes: string[]}) => Promise<any>>,
 *   rider: () => string,
 * }} options
 */
function createAnswerer({tools, rider}) {
    /** @param {{tool: string, args: any, scopes: string[], rider: string}} call */
    return async function answer({tool, args, scopes, rider: wanted}) {
        if(wanted !== rider()) return {code: 'other-rider'};
        if(!Object.hasOwn(tools, tool)) return {code: 'failed', message: 'This version of DAFT.fit does not have this tool yet.'};
        try {
            const result = await tools[tool](args ?? {}, {scopes});
            try { assertNoSecrets(result); } catch(e) { return {code: 'refused'}; }
            return {result};
        } catch(e) {
            if(e instanceof CoachError) return {code: 'tool', message: e.message};
            console.warn(':coach', tool, e);
            return {code: 'failed'};
        }
    };
}

export { createAnswerer, CoachError };
