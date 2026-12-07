// @ts-check
//
// The native half of "Connect a computer": PhoneLinkPlugin.java serves WSS
// on this phone's Wi-Fi or hotspot address and passes frames through. This
// wraps it as the NativeLink phone-host.js expects.
//

import { registerPlugin } from '@capacitor/core';

/** @type {any} */
const PhoneLink = registerPlugin('PhoneLink');

/** @returns {import('../../daft-backend/phone-host.js').NativeLink} */
function nativePhoneLink() {
    return {
        start: ({port = 0, awake = true} = {}) => PhoneLink.start({port, awake}),
        awake: (on) => PhoneLink.awake({on}),
        send: async (id, data) => Boolean((await PhoneLink.send({id, data}))?.sent),
        disconnect: (id) => PhoneLink.disconnect({id}),
        stop: () => PhoneLink.stop(),
        on(event, fn) {
            const handle = PhoneLink.addListener(event, fn);
            return () => { Promise.resolve(handle).then(h => h?.remove?.()).catch(() => {}); };
        },
    };
}

export { nativePhoneLink };
