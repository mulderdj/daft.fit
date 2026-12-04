// @ts-check
//
// After a sign-in (or the first account's sign-up): the account is linked
// to a rider on this device, the same way from the rider menu and the
// welcome screen. Never into a rider that holds another account's rides and
// settings: then the account's own rider (switched to, the page reloads) or
// a new one.
//
//   completeSignIn({token, user}) -> {switched: true} (the page reloads)
//                                  | {switched: false, synced: Promise} (linked to this rider, syncing)
//

import { riders } from '../riders.js';
import { applyRole } from '../coach/role.js';
import { syncNow } from './sync.js';

/** @param {{token: string, user: {id: string, username: string, role: string, displayName: string}}} res */
function completeSignIn({token, user}) {
    const account = {accountId: user.id, username: user.username, role: user.role, token, displayName: user.displayName};
    const place = riders.placeAccount(user.id);
    if(place.switchTo) {
        riders.linkAccount(place.switchTo.id, account);
        riders.switchTo(place.switchTo.id);
        return {switched: true};
    }
    if(place.add) {
        const r = riders.add(user.displayName);
        riders.linkAccount(r.id, account);
        riders.switchTo(r.id);
        return {switched: true};
    }
    riders.linkAccount(riders.current().id, account);
    applyRole();          // a coach lands on the Feed, with their athletes
    return {switched: false, synced: syncNow().catch(() => {})};
}

export { completeSignIn };
