// @ts-check
//
// The native half of "Connect a computer": PhoneLinkPlugin.java serves WSS
// on this phone's Wi-Fi or hotspot address and passes frames through. This
// wraps it as the NativeLink phone-host.js expects.
//

import { registerPlugin } from '@capacitor/core';
import { lock } from '../../lock.js';

/** @type {any} */
const PhoneLink = registerPlugin('PhoneLink');

/** @returns {import('../../daft-backend/phone-host.js').NativeLink} */
function nativePhoneLink() {
    return {
        start: async ({port = 0, awake = true, ask = false} = {}) => {
            try {
                const res = await PhoneLink.start({port, awake, ask});
                if(awake) lock.hold('pairing');
                else lock.release('pairing');
                return res;
            } catch(err) {
                lock.release('pairing');
                throw err;
            }
        },
        awake: (on) => {
            if(on) lock.hold('pairing');
            else lock.release('pairing');
            return Promise.resolve();
        },
        send: async (id, data) => Boolean((await PhoneLink.send({id, data}))?.sent),
        disconnect: (id) => PhoneLink.disconnect({id}),
        stop: () => {
            lock.release('pairing');
            return PhoneLink.stop();
        },
        on(event, fn) {
            const handle = PhoneLink.addListener(event, fn);
            return () => { Promise.resolve(handle).then(h => h?.remove?.()).catch(() => {}); };
        },
    };
}

export { nativePhoneLink };
