// @ts-check
//
// A challenge's patch: a flat geometric emblem in the challenge's colour,
// inside a rim in its tier's metal (Phase 9b). SVG only, no images.

const TIER_RIM = { bronze: '#b0743a', silver: '#a9b2bc', gold: '#d4a017', signature: '#7a5cff' };
const SHAPES = {
  circle: '<circle cx="32" cy="32" r="15"/>',
  hexagon: '<path d="M32 15 47 23.5V40.5L32 49 17 40.5V23.5Z"/>',
  shield: '<path d="M32 15 46 20V31C46 40 40 46 32 49 24 46 18 40 18 31V20Z"/>',
  diamond: '<path d="M32 14 49 32 32 50 15 32Z"/>',
  chevron: '<path d="M17 22 32 34 47 22V32L32 44 17 32Z"/>',
  triangle: '<path d="M32 15 49 46H15Z"/>',
};

const COLOR = /^#[0-9a-f]{6}$/;

/**
 * @param {{tier?: string, emblem?: {shape: string, color: string}}} rules
 * @param {{size?: number, label?: string}} [o]
 */
function emblemSvg(rules, { size = 48, label = '' } = {}) {
  const rim = TIER_RIM[/** @type {keyof typeof TIER_RIM} */ (rules.tier)] ?? TIER_RIM.bronze;
  const shape = SHAPES[/** @type {keyof typeof SHAPES} */ (rules.emblem?.shape ?? 'circle')] ?? SHAPES.circle;
  const fill = COLOR.test(rules.emblem?.color ?? '') ? rules.emblem?.color : '#4a90d9';
  const aria = label ? `role="img" aria-label="${label.replace(/[<>&"]/g, '')}"` : 'aria-hidden="true"';
  return `<svg class="emblem" viewBox="0 0 64 64" width="${size}" height="${size}" ${aria}>`
    + `<circle cx="32" cy="32" r="29" fill="#1b1f24" stroke="${rim}" stroke-width="5"/>`
    + `<circle cx="32" cy="32" r="23.5" fill="none" stroke="${rim}" stroke-opacity=".45" stroke-width="1"/>`
    + `<g fill="${fill}">${shape}</g></svg>`;
}

export { emblemSvg, TIER_RIM, SHAPES };
