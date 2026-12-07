//
// DAFT.fit's MCP tools. Provider-neutral: every tool says what it returns and
// in which units. The work and every check happen in the desktop app.
//

import { z } from 'zod';
import { DaftError } from './client.mjs';

const READ = {readOnlyHint: true, destructiveHint: false, idempotentHint: true, openWorldHint: false};
const WRITE = {readOnlyHint: false, destructiveHint: false, idempotentHint: false, openWorldHint: true};

const validDay = s => {
    if(!/^\d{4}-\d{2}-\d{2}$/.test(s)) return false;
    const d = new Date(`${s}T00:00:00Z`);
    return Number.isFinite(d.getTime()) && d.toISOString().slice(0, 10) === s;
};
const DAY = z.string().refine(validDay, 'a real calendar day as YYYY-MM-DD');

function registerTools(server, call) {
    const tool = (name, config) => server.registerTool(name, config, async args => {
        try {
            return {content: [{type: 'text', text: JSON.stringify(await call(name, args ?? {}))}]};
        } catch(e) {
            if(!(e instanceof DaftError)) console.error(':mcp', name, e?.message);
            return {isError: true, content: [{type: 'text', text: e instanceof DaftError ? e.message : 'Something went wrong in the DAFT.fit MCP server.'}]};
        }
    });

    tool('get_athlete', {
        title: 'Athlete and readiness',
        description: 'The rider now: FTP, weight, thresholds, rider model and readiness. Start here.',
        inputSchema: z.object({}),
        annotations: READ,
    });

    tool('get_health', {
        title: 'Health data',
        description: 'Health data per day. Needs a key that may read health data.',
        inputSchema: z.object({from: DAY.optional(), to: DAY.optional()}),
        annotations: READ,
    });

    tool('plan_workout', {
        title: 'Plan a workout',
        description: 'Adds a workout to the plan on a day. Needs a key that may change the plan. Ask the rider first.',
        inputSchema: z.object({day: DAY, workout_id: z.string().optional().describe('a workout id from list_workouts')}),
        annotations: WRITE,
    });
}

export { registerTools, DAY };
