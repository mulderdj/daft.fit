/**
 * Crisp functional inline SVG icons (16x16 / 20x20 stroke icons).
 * Strictly no emoticons or emoji anywhere in the UI.
 */

function svg(pathMarkup: string, size = 16): string {
  return (
    `<svg class="icon" width="${size}" height="${size}" viewBox="0 0 24 24" ` +
    `fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" ` +
    `stroke-linejoin="round" aria-hidden="true">${pathMarkup}</svg>`
  );
}

export const icons = {
  sync: (size = 16): string =>
    svg(
      `<path d="M21 12a9 9 0 0 0-9-9 9.75 9.75 0 0 0-6.74 2.74L3 8"/>` +
        `<path d="M3 3v5h5"/>` +
        `<path d="M3 12a9 9 0 0 0 9 9 9.75 9.75 0 0 0 6.74-2.74L21 16"/>` +
        `<path d="M16 16h5v5"/>`,
      size,
    ),
  upload: (size = 16): string =>
    svg(
      `<path d="M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4"/>` +
        `<polyline points="17 8 12 3 7 8"/>` +
        `<line x1="12" y1="3" x2="12" y2="15"/>`,
      size,
    ),
  shieldCheck: (size = 14): string =>
    svg(
      `<path d="M12 22s8-4 8-10V5l-8-3-8 3v7c0 6 8 10 8 10"/>` +
        `<path d="m9 12 2 2 4-4"/>`,
      size,
    ),
  alert: (size = 14): string =>
    svg(
      `<circle cx="12" cy="12" r="10"/>` +
        `<line x1="12" y1="8" x2="12" y2="12"/>` +
        `<line x1="12" y1="16" x2="12.01" y2="16"/>`,
      size,
    ),
  copy: (size = 14): string =>
    svg(
      `<rect x="9" y="9" width="13" height="13" rx="2" ry="2"/>` +
        `<path d="M5 15H4a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2h9a2 2 0 0 1 2 2v1"/>`,
      size,
    ),
  trash: (size = 14): string =>
    svg(
      `<polyline points="3 6 5 6 21 6"/>` +
        `<path d="M19 6v14a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2V6m3 0V4a2 2 0 0 1 2-2h4a2 2 0 0 1 2 2v2"/>`,
      size,
    ),
  back: (size = 16): string =>
    svg(
      `<line x1="19" y1="12" x2="5" y2="12"/>` +
        `<polyline points="12 19 5 12 12 5"/>`,
      size,
    ),
  settings: (size = 16): string =>
    svg(
      `<circle cx="12" cy="12" r="3"/>` +
        `<path d="M19.4 15a1.65 1.65 0 0 0 .33 1.82l.06.06a2 2 0 1 1-2.83 2.83l-.06-.06a1.65 1.65 0 0 0-1.82-.33 1.65 1.65 0 0 0-1 1.51V21a2 2 0 1 1-4 0v-.09a1.65 1.65 0 0 0-1-1.51 1.65 1.65 0 0 0-1.82.33l-.06.06a2 2 0 1 1-2.83-2.83l.06-.06a1.65 1.65 0 0 0 .33-1.82 1.65 1.65 0 0 0-1.51-1H3a2 2 0 1 1 0-4h.09a1.65 1.65 0 0 0 1.51-1 1.65 1.65 0 0 0-.33-1.82l-.06-.06a2 2 0 1 1 2.83-2.83l.06.06a1.65 1.65 0 0 0 1.82.33h.01a1.65 1.65 0 0 0 1-1.51V3a2 2 0 1 1 4 0v.09a1.65 1.65 0 0 0 1 1.51h.01a1.65 1.65 0 0 0 1.82-.33l.06-.06a2 2 0 1 1 2.83 2.83l-.06.06a1.65 1.65 0 0 0-.33 1.82v.01a1.65 1.65 0 0 0 1.51 1H21a2 2 0 1 1 0 4h-.09a1.65 1.65 0 0 0-1.51 1z"/>`,
      size,
    ),
  activity: (size = 16): string =>
    svg(`<polyline points="22 12 18 12 15 21 9 3 6 12 2 12"/>`, size),
  key: (size = 15): string =>
    svg(
      `<circle cx="7.5" cy="15.5" r="5.5"/>` +
        `<path d="m21 2-9.6 9.6"/>` +
        `<path d="m15.5 7.5 3 3L22 7l-3-3"/>`,
      size,
    ),
  download: (size = 14): string =>
    svg(
      `<path d="M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4"/>` +
        `<polyline points="7 10 12 15 17 10"/>` +
        `<line x1="12" y1="15" x2="12" y2="3"/>`,
      size,
    ),
  link: (size = 14): string =>
    svg(
      `<path d="M10 13a5 5 0 0 0 7.54.54l3-3a5 5 0 0 0-7.07-7.07l-1.72 1.71"/>` +
        `<path d="M14 11a5 5 0 0 0-7.54-.54l-3 3a5 5 0 0 0 7.07 7.07l1.71-1.71"/>`,
      size,
    ),
  lock: (size = 14): string =>
    svg(
      `<rect x="3" y="11" width="18" height="11" rx="2" ry="2"/>` +
        `<path d="M7 11V7a5 5 0 0 1 10 0v4"/>`,
      size,
    ),
  plus: (size = 14): string =>
    svg(
      `<line x1="12" y1="5" x2="12" y2="19"/>` +
        `<line x1="5" y1="12" x2="19" y2="12"/>`,
      size,
    ),
};
