# Branding: logo, theme, type and icons

Status: approved by DJ 2026-12-07 with the picks in section 7 (charcoal background, Barlow Condensed for dense
numbers, flat icon below 64 px). Placed after Phase 9; building starts then.
Source artwork: [daft-logos-2026-12-07.pdf](assets/branding/daft-logos-2026-12-07.pdf)
(DJ's light and dark lockups and the `df` app icon; vector, no raster images inside).

## 1. Audit

The style system from the 2026-11-22 spec is in good shape: every colour, size and font
comes from tokens in `packages/ui/css/tokens.css` and `tokens-sport.css`, and page CSS
almost never sets its own colours. Branding is mostly a change of token values plus new
assets, not a rewrite of screens.

| Part | There now | What Branding changes |
|---|---|---|
| Logo | An inline SVG cyclist drawing with "DAFT.fit" set in Saira Bold Italic, `fit` in `#2E95F3`, on the About card (`src/index.html` ~1336) and as `src/images/logo/{icon,lockup}{,-light}.svg` and PNGs | Replaced by DJ's lockups and `df` mark |
| App icons | `logo-{192,512,1024}.png`, `logo-maskable-512.png`, favicons 16–180 px; Electron uses `logo-512.png`; Android mipmaps with a white `ic_launcher_background`; Android `splash.png` in 10 density folders; PWA `theme_color` `#151B23` | All regenerated from the `df` mark; Android gets an adaptive icon with a monochrome layer for themed icons |
| Colour | Three palettes: default (slate, accent `#4C9AFF` dark / `#1660C9` light), Abricot Siena, and Material You from a seed colour. Each has dark, light and auto | A new default palette from the logo; the old slate palette stays as an option |
| Sport colours | Zones 1–7, HR, cadence, W′bal, Strava / intervals / Garmin brand colours | Unchanged (they are data, not brand). Zone 2 blue is checked against the new accent so they don't read as the same thing |
| Hard-coded colours | 1 hex in page CSS; 66 in JS, mostly chart series (`graph.js` 17, `models.js` 9, `training-dashboard.js` 7, `route-map.js` 7) | Checked; brand-coloured ones move to tokens |
| Fonts | Self-hosted woff2: Barlow 400/500/600 (text), Barlow Condensed 500/600/700 (numbers), Saira 700 italic (logo only). Two weight tokens in real use (`--weight-medium` 51×, `--weight-bold` 86×), 20 hard-coded `font-weight` values, two `ui-monospace` stacks for keys and codes | Lexend Deca becomes the main face with a wider weight range; see section 3 |
| Icons | A sprite of 28 `<symbol>`s in `index.html`, mostly Material Design at 24 px, mixing two drawing grids (`0 0 24 24` and Material Symbols' `0 -960 960 960`); 64 `<svg>` in `index.html` and inline SVG in 14 JS files; brand glyphs for Strava and intervals.icu | One icon family at one stroke weight, in one sprite |
| Checks | `npm run check:visual` opens every page at phone, tablet and desktop, dark and light, and fails on overflow and small tap targets | Lexend Deca is wider than Barlow, so this check is the main guard against numbers overflowing tiles |

## 2. Logo

From the PDF:

- **Wordmark:** `daft` in lowercase heavy geometric sans (Lexend Deca Black matches it), then `fit`
  leaning, in light weight, in blue `#0099CC`. A line of four dots rises under and through the
  word: dark red `#B80000`, red `#FF0000`, orange `#FF9900`, teal `#00CC99`, joined by a thin line
  (black on light, white on dark). It reads as form going up, which suits a training app.
- **Lockups:** light (black text, white tile, black outline) and dark (white text, black tile).
- **App mark:** `d` in white with a blue leaning `f` and the same dot line, on a dark tile with a
  brushed diagonal texture (greys `#060606` to `#3F3F3F`).

The PDF converts cleanly to SVG paths (`pdftocairo -svg`: 190 paths, no images). Its text is live
text in an embedded font, so the build turns it into outlines: the logo then renders the same
everywhere without loading a font.

Proposed asset set (all SVG first, PNG only where a platform needs it):

| Asset | Use |
|---|---|
| `lockup-dark.svg`, `lockup-light.svg` | About card, splash, README, store listing |
| `wordmark.svg` (no tile, `currentColor` text, fixed dot colours) | App bar or page header where a brand mark fits |
| `mark.svg` (`df` + dots, full detail) | App icon from 192 px up |
| `mark-small.svg` (no texture; dots and line slightly heavier) | Favicons 16–64 px, where the brushed texture and thin line turn to noise |
| `mark-mono.svg` (one colour) | Android 13+ themed icon, notification icon |
| Android adaptive icon | Foreground: `df` + dots inside the 66 dp safe zone. Background: the dark brushed tile |
| Electron `icon.png` 1024, `.ico`, `.icns` | Desktop app |
| PWA icons and `maskable` 512 | Web install |
| Android splash | Dark tile with the mark, replacing the current `splash.png` set |

Text keeps the name as **DAFT.fit**; only the logo is lowercase.

## 3. Type

**Lexend Deca** (SIL Open Font License, variable weight 100–900, self-hosted woff2 as the app is
offline-first; latin and latin-ext subsets like Barlow now). Lexend was designed for reading ease,
which fits a screen read mid-interval. It has no italic: leaning text such as `fit` in the logo is
drawn, not typed, and the UI doesn't use italics.

Weights carry the hierarchy, not just size:

| Token | Weight | Use |
|---|---|---|
| `--weight-black` (new) | 900 | Page titles, hero numbers on the ride screen, the big number on a stat card |
| `--weight-bold` | 700 (was 600) | Card titles, buttons, active tab |
| `--weight-medium` | 500 | Labels, list row titles, table headers |
| `--weight-regular` | 400 | Body text, form fields |
| `--weight-light` (new) | 300 | Units next to numbers (`W`, `bpm`, `km/h`), secondary lines, large captions. Not below 16 px on dark |

Other typefaces, each with one job:

| Role | Face | Why |
|---|---|---|
| Text, headings, hero numbers | Lexend Deca | The brand face |
| Dense numbers (tables, chart axes, small metric tiles) | Barlow Condensed (kept) | Lexend Deca is wide; six numbers across a phone tile don't fit. Barlow Condensed's narrow, tabular figures do |
| Keys, pairing codes, IDs | JetBrains Mono (OFL), replacing the two `ui-monospace` stacks | Clear `0/O` and `1/l` when a rider copies a code by eye |
| Barlow (text) and Saira (old logo) | Removed | |

Batch 1 checks whether Lexend Deca has tabular figures (`tnum`). If not, numbers that change live
keep `font-variant-numeric: tabular-nums` on Barlow Condensed so they don't jitter.

## 4. Colour

A new default palette, **daft**, from the logo. The old default becomes **Slate** in Settings;
Abricot and Material You stay.

| Role | Dark | Light | From |
|---|---|---|---|
| `--bg` / `--surface` / `--surface-2` | Neutral charcoal (about `#101112` / `#1A1B1D` / `#242628`) | White and light greys | The black tile and brushed greys, replacing the blue slate |
| `--accent` | `#0099CC` (5.7:1 on the dark bg) | `#007AA3` (4.9:1 on white; `#0099CC` is only 3.3:1) | `fit` blue |
| `--on-accent` | `#000000` | `#FFFFFF` | |
| `--good` | `#00CC99` | `#00805F` | Teal dot |
| `--warn` | `#FF9900` | `#B35F00` | Orange dot |
| `--danger` | `#FF4D4D` (tuned from `#FF0000`, 4.7:1) | `#B80000` | Red dots |
| Brand gradient (logo, splash, progress accents only) | `#B80000` → `#FF0000` → `#FF9900` → `#00CC99` | same | The dot line |

Every pair is checked for WCAG AA (4.5:1 text, 3:1 large text and controls) in both themes before
it lands; the values above are the starting point. The Material You palette keeps generating its
own accent from the seed.

## 5. Icons

**Material Symbols Rounded** (Apache 2.0), drawn as SVG and bundled into one sprite at build time,
no icon font and no network. Reasons: about half of today's sprite already comes from Material, it
has the sport icons the app needs (bike, run, heart, bolt, timer, mountain, shoe), and its weight
axis lets icons sit at weight 300 next to light text and 500 next to medium labels, matching
Lexend's rounded geometric shapes.

- One grid (24 px, `0 -960 960 960`), one default weight (400), filled for active states.
- The 28 existing symbols and the inline SVGs in JS move to the sprite; a small helper returns
  `<svg><use href="#icon--name"></svg>`.
- Brand glyphs (Strava, intervals.icu, Garmin) stay as their owners draw them.
- Two DAFT.fit icons of our own: the `df` mark and the rising dot line (for form and progress).

## 6. Batches

1. **Tokens and type.** Lexend Deca and JetBrains Mono woff2 in `packages/ui/fonts`; drop Barlow
   and Saira; weight tokens; the `daft` palette (dark, light, auto) as default, old default kept
   as Slate; the 20 hard-coded weights and brand-coloured JS hex values onto tokens; `theme_color`.
   Check: contrast script over every role pair, `npm run check:visual` on all pages, unit tests.
2. **Logo and app icons.** SVG assets from the PDF (outlined text), About card, splash, PWA icons,
   favicons, Electron icons, Android adaptive + monochrome icon and splash. Check: Electron build
   and Android debug build in CI; Android emulator check is DJ's (no SDK in the cloud).
3. **Icons.** Material Symbols Rounded sprite, migrate the 28 symbols and the JS inline SVGs, icon
   helper. Check: visual check, and no `<svg>` with a path left inline outside the sprite.
4. **Polish.** Type hierarchy pass page by page (ride, training, plan, progress, analysis,
   settings) with before/after screenshots for DJ, phone daylight check of the new dark and light
   themes, README and store images.

## 7. Questions

1. **Where in the order?** Decided 2026-12-07: after Phase 9. Batch 4 then also covers the screens
   Phases 8b and 9 add.
2. **Dark background:** neutral charcoal from the logo (proposed), or keep the blue-slate tint?
3. **Numbers:** Barlow Condensed for dense numbers (proposed), or Lexend Deca everywhere and accept
   fewer numbers per tile on a phone?
4. **Brushed texture** on the app icon at every size, or flat dark below 64 px (proposed)?
