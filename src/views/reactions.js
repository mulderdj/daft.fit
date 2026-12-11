// @ts-check
//
// The reactions members give a circle post, as they look. These emoji are what
// the rider sends and reads (content, like a chat), not icons: icons stay in the
// SVG sprite. The only file allowed emoji (test/icons.test.js).

/** @type {Readonly<Record<import('../daft-protocol/circles.js').CircleReact, string>>} */
const REACT_EMOJI = Object.freeze({like: '👍', heart: '❤️', fire: '🔥', clap: '👏', strong: '💪', none: ''});

export { REACT_EMOJI };
