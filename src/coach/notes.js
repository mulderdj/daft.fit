//
// add_ride_note: an AI app writes a note on a ride. It can only add; the
// rider's own notes are out of its reach, and only the rider deletes one.
//
//   source.summaries()          every ride
//   source.addNote(id, text)    the note, or null when the ride is full
//   source.assertNoSecrets(x)   throws when x holds a key or password
//

import { countable, isCycling } from '../training/merge.js';
import { AI_NOTE_LENGTH, AI_NOTES_MAX } from '../training/ai-notes.js';
import { CoachError } from './error.js';

function createNoteTools(source) {
    // one at a time: each adds to what the one before it left
    let last = Promise.resolve();

    async function addRideNote({ride_id: id, text} = {}) {
        if(typeof id !== 'string' || !id) throw new CoachError('Give a ride_id from list_rides, or "latest".');
        const note = typeof text === 'string' ? text.trim() : '';
        if(!note || note.length > AI_NOTE_LENGTH) throw new CoachError(`Give the note as text, at most ${AI_NOTE_LENGTH} characters.`);
        try { source.assertNoSecrets({text: note}); } catch(e) { throw new CoachError('This note contains something that looks like a key or password; it was not stored.'); }
        const all = await source.summaries();
        const ride = id === 'latest' ? countable(all).filter(isCycling).at(-1) : all.find(s => s.id === id);
        if(!ride) throw new CoachError(`No ride with id ${id.slice(0, 80)}. list_rides gives the ids.`);
        if(!await source.addNote(ride.id, note)) throw new CoachError(`This ride already has ${AI_NOTES_MAX} notes; the rider can delete some in DAFT.fit.`);
        return {added: true, ride_id: ride.id, day: ride.day, name: ride.name ?? null, note: 'It is on the ride\'s page, marked as written by AI.'};
    }

    return {
        add_ride_note: args => {
            const run = last.then(() => addRideNote(args));
            last = run.catch(() => {});
            return run;
        },
    };
}

export { createNoteTools };
