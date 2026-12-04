// @ts-check
//
// Comments on training days (sharing): one thread per day, on the rider's
// own days or, under a share with the comment permission, an athlete's.
//   list()            every comment on those days, oldest first (a ride's
//                     comments carry its rideId)
//   add(day, text, rideId?)  the new comment (on the ride when given)
//   remove(id)        your own comment
// Notices: unread() lists new comments by others per athlete (your own id for
// your days); markRead(athleteId) marks one athlete's (or your own) as read.
//

/**
 * @param {{api: any, athleteId?: string | null}} options
 */
function createCommenter({api, athleteId = null}) {
    const as = athleteId ? {athlete: athleteId} : {};
    return Object.freeze({
        athleteId,
        async list() {
            return (await api.get('/me/comments', as))?.comments ?? [];
        },
        async add(day, text, rideId = null) {
            return (await api.post('/me/comments', rideId ? {day, text, rideId} : {day, text}, as))?.comment ?? null;
        },
        async remove(id) {
            await api.delete(`/me/comments/${encodeURIComponent(id)}`, as);
        },
    });
}

/** @param {any} api */
async function unreadComments(api) {
    try { return (await api.get('/me/comments/unread'))?.unread ?? []; } catch(e) { return []; }
}

/** @param {any} api @param {string} athleteId */
async function markCommentsRead(api, athleteId) {
    try { await api.post('/me/comments/read', {athleteId}); } catch(e) { /* next time */ }
}

export { createCommenter, unreadComments, markCommentsRead };
