# Branding: logo, theme, type and icons

Status: approved by DJ 2026-12-07 with all four Part D picks; Batches 1 to 4 in progress. Placed after
Phase 8 and before Phase 8b.

Already decided by DJ (2026-12-07, first version of this spec): neutral charcoal instead of the blue
slate, Barlow Condensed for dense numbers, and a flat app icon without the brushed texture below 64 px.

Source artwork: [daft-logos-2026-12-07.pdf](assets/branding/daft-logos-2026-12-07.pdf).

---

## Part A — Current visual system audit

### A1. The source artwork

Inspected with `pdfinfo`, `pdffonts`, `pdftocairo -svg` and `pdftoppm -r 150`. One A4 landscape page,
written by Microsoft Print to PDF. Fully vector: 190 paths after conversion, no raster images. The
letters are live text in two embedded TrueType fonts (`CIDFont+F1`, `CIDFont+F2`), so the build must
turn them into outlines before the logo can render without those fonts.

Exact colours, read from the PDF's fill operators:

| Colour | Hex | Where |
|---|---|---|
| Fit blue | `#0099CC` | `fit` in both lockups, `f` in the mark |
| Teal | `#00CC99` | Fourth (highest) dot |
| Orange | `#FF9900` | Third dot |
| Red | `#FF0000` | Second dot |
| Dark red | `#B80000` | First (lowest) dot |
| Black | `#000000` | `daft` and outline on light; dark tile; line on light |
| White | `#FFFFFF` | Light tile; `daft`, `d` and line on dark; dot outlines on dark |
| Brushed greys | `#060606` to `#3F3F3F` in 60 steps | Diagonal hairlines on the mark's tile |

Variants present (and missing):

| Variant | In the PDF | Geometry (measured at 150 dpi) |
|---|---|---|
| Horizontal lockup, light | Yes | Tile about 3:2, rounded corners, 1 pt black outline. `daft` heavy lowercase, `fit` light and leaning, dots rising left to right under `daft` and up past `fit` |
| Horizontal lockup, dark | Yes | Same geometry, black tile, white text and line |
| `df` app mark | Yes | Square tile, corner radius about 17 % of the side, brushed dark texture. White `d`, blue leaning `f` superscript, same four dots |
| Stacked lockup | No | — |
| Wordmark without tile | No | Derived in Batch 1 from the lockups |
| Monochrome | No | Derived in Batch 1 (Android themed icon needs it) |
| Clear-space and minimum-size rules | No | Proposed in B1 |

The dots are 15 px across on a 309 px mark, about 5 % of its width. At 48 px they are 2.4 px; at 16 px
under 1 px. That is the reason for the simplified small mark (decided: flat below 64 px).

### A2. Logos and app icons today

| Platform | File | Size / format | Notes |
|---|---|---|---|
| Web, About card | inline `<svg class="about__logo">` in `src/index.html` (~line 1336) | vector, 970×545 viewBox | Cyclist drawing in gradients plus "DAFT.fit" set in Saira 700 italic, `fit` in `#2E95F3` |
| Web | `src/images/logo/icon.svg`, `icon-light.svg`, `lockup.svg`, `lockup-light.svg`, `lockup.png` | SVG; PNG 970×545 | Same drawing; gradients `#1E7FE8`–`#EAF4FF` hard-coded |
| Web favicons | `src/favicon-16/32/64.png`, `favicon-180.png` (apple-touch) | PNG | Linked in `index.html` lines 9–12 |
| PWA | `src/manifest.webmanifest` → `logo-192/512/1024.png`, `logo-maskable-512.png` | PNG | `theme_color` and `background_color` `#151B23` |
| Electron window | `electron/write-config.cjs` copies `logo-512.png` to `electron/icon.png`; `main.cjs:242` uses it | PNG 512 | No `.ico`/`.icns`; `package.json` builder `icon` also `logo-512.png` (lines 102, 124). No tray icon |
| Android launcher | `mipmap-*/ic_launcher.png`, `ic_launcher_round.png`, `ic_launcher_foreground.png` (432 px at xxxhdpi) | PNG | Adaptive XML in `mipmap-anydpi-v26`; background is `@color/ic_launcher_background` = `#FFFFFF`. No monochrome layer, so no Android 13+ themed icon |
| Android splash | `drawable*/splash.png` in 11 density/orientation folders (1280×1920 at port-xxxhdpi) | PNG | Shown by `AppTheme.NoActionBarLaunch` |

### A3. Colour today

All core colours are tokens in `packages/ui/css/tokens.css` (core roles) and `tokens-sport.css`
(zones, series, connector brands). Page CSS has 1 stray hex value.

| Palette | Selected by | Dark accent / bg | Light accent / bg |
|---|---|---|---|
| Default (slate) | no `data-palette` | `#4C9AFF` / `#151B23` | `#1660C9` / `#ECEFF3` |
| Abricot Siena | `data-palette="abricot"` | `#FFD7B3` / `#17120F` | `#A5522A` / `#FAF7F2` |
| Material You | `data-palette="material"` + seed colour, generated at runtime by `applyMaterialTheme` (`src/views/data-views.js` ~1650) | from seed | from seed |

There is no monochrome preset. Each palette has dark, light and auto (follows the system).

Sport tokens (unchanged by this spec): zones 1–7 dark `#8E98A6 #4D9BFF #3DC2C8 #57C965 #F8C73A #FF7852
#FF5C4D`, light `#525861 #0F62C9 #0E747B #187530 #8F6000 #B83E14 #C41E12`; HR, cadence, W′bal series;
Strava `#C83A00`, intervals.icu `#3A7BD5`, Garmin `#4A4A4A`. Zones pass AA on the proposed backgrounds
(dark 6.2–11.9:1, light 5.5–7.2:1).

66 hex values sit in JS, mostly chart series: `views/graph.js` 17, `models/models.js` 9,
`training-dashboard.js` 7, `charts/route-map.js` 7, `analysis/ride-chart.js` 6, `data-views.js` 5.

### A4. Typography today

| Family | Weights bundled | Role |
|---|---|---|
| Barlow | 400, 500, 600 (latin, latin-ext woff2) | `--font-text` |
| Barlow Condensed | 500, 600, 700 | `--font-num` |
| Saira | 700 italic | Old logo only |
| `ui-monospace` stacks | system | Keys (`rider-menu.css:482`), sensor panel (`sensor-panel.css:165`) |

272 KB of woff2 in `packages/ui/fonts` (copied in `src/fonts`). No CDN. Weight tokens:
`--weight-regular` 400 (4 uses), `--weight-medium` 500 (51), `--weight-bold` 600 (86); 20 hard-coded
`font-weight` values (400/500/600/700). `tabular-nums` is set in 40 places, including the live ride
tiles (`ride.css` 364, 378, 577) and `primitives.css` 118, 302.

Font features, checked with fontTools:

| Font | `tnum` | Digit widths (of 1000) |
|---|---|---|
| Barlow Condensed 600 | yes | 274–459 proportional, tabular via `tnum` |
| Barlow 600 | yes | 353–585 |
| **Lexend Deca (variable 100–900)** | **no** | **500–620, proportional only** |
| JetBrains Mono 400 | fixed pitch | 600 |

So Lexend Deca cannot hold live numbers still: a power readout would shift sideways as digits change.
Live and dense numbers stay on Barlow Condensed with `tnum`.

### A5. Icons today

Three sources with three drawing styles:

1. **Sprite** in `src/index.html` (line ~1490): 28 `<symbol>`s, mostly Material Design filled at
   24 px, some on Material Symbols' `0 -960 960 960` grid. 25 are referenced; `icon--strava`,
   `icon--intervals` and `icon--image` are unused.
2. **Inline paths in `index.html`**: the device-card chevron copied 7 times, toggle buttons on every
   connection card, sound up/down/mute and add/remove copied outside the sprite (lines 539–557), the
   header sensor icons.
3. **Inline SVG in JS** (14 files): stroked outline icons (fullscreen, close, import, edit layout in
   `app-fullscreen.js`, `route-map.js`, `ride-chart.js`, `training-page.js`) next to filled Material
   ones (delete, back, share in `ride-page.js`), and the stroked sensor set in `sensor-icons.js`
   (trainer, HR, ANT+ HR, power meter, speed/cadence, SmO2, core temp, Open Bike Control, GPS).

Not icons, and out of scope: charts (`ride-thumb.js`, `workout-graph.js`, `ride-indicator.js` arc,
Moxy graph), QR codes (`qr-code.js`). No icon library is installed. One emoji is used as an icon: 💬
for notes in `training/calendar.js:190` and `training/feed.js:143`.

### A6. Inconsistencies found

- Filled and stroked icons side by side, on two grids, and copies of the same path in up to 7 places.
- 3 unused sprite symbols; 1 emoji used as an icon.
- `--weight-bold` is 600 while 8 hard-coded rules use 700.
- Saira bundled for one logo; the logo's `fit` blue `#2E95F3` matches no token.
- Light accent `#1660C9` and the new `fit` blue are different hues; zone 2 blue `#4D9BFF` sits close to
  `#0099CC` and needs a check side by side in Batch 4.
- Android adaptive icon on a white background with a full-bleed foreground PNG, no monochrome layer;
  `styles.xml` names `colorPrimary` and `colorAccent` without an app `colors.xml`.
- Electron ships one 512 px PNG: blurry on Windows taskbars at 125–150 % and no macOS `.icns`.
- PWA `theme_color` is fixed to the slate background, so Android's task switcher shows slate under any palette.

---

## Part B — Target brand and design system

### B1. Logos and app icons

Lockup files (SVG, text outlined, in `src/images/logo/`):

| File | From | Used for |
|---|---|---|
| `lockup-light.svg` | PDF light lockup | About card and splash in light themes, README, store listing |
| `lockup-dark.svg` | PDF dark lockup | About card and splash in dark themes |
| `wordmark.svg` | Lockup without tile; `daft` and line in `currentColor`, `fit` and dots fixed | Header of the desktop sidebar and the wide app bar |
| `mark.svg` | PDF `df` mark with brushed tile | App icons 64 px and up |
| `mark-small.svg` | `df` + dots on a flat `#1A1B1D` tile, dots 12 % of the width, line 2× | Favicons, 16–48 px |
| `mark-glyph.svg` | `df` + dots, no tile, `currentColor` + fixed dots | Collapsed rail and phone header |
| `mark-mono.svg` | `df` + dots in one colour, no tile | Android 13+ themed icon, notification icon |

Rules: clear space around a lockup equals the height of the `d` bowl; the wordmark is not shown below
96 px wide, the glyph not below 20 px; dots are never recoloured (only the line follows the theme).
Text writes the name as **DAFT.fit**; only the logo is lowercase.

Platform targets:

| Platform | Target |
|---|---|
| Web | `favicon.svg` (from `mark-small`) + PNG 16/32/64; apple-touch 180 from `mark` |
| PWA | 192, 512, 1024 from `mark`; maskable 512 with the mark inside the 80 % safe circle; `theme_color` follows the palette at runtime (already done for `<meta name="theme-color">`), manifest default `#101112` |
| Electron | 1024 PNG master → `icon.ico` (16, 24, 32, 48, 64, 128, 256), `icon.icns`, `icon.png` 512; `write-config.cjs` copies the right one per OS |
| Android launcher | Adaptive icon: foreground vector drawable (`df` + dots inside the 66 dp safe zone of 108 dp), background vector drawable (flat `#1A1B1D` with a light diagonal texture that survives scaling), monochrome layer from `mark-mono`; legacy PNG mipmaps regenerated |
| Android splash | Android 12+ splash API: `windowSplashScreenAnimatedIcon` = foreground drawable, background `#101112`; old `splash.png` set replaced by one drawable |

### B2. Colour

New default palette **daft**, built from the logo colours. Contrast is checked against `--bg` / `--surface`.

| Role | Dark | Light | Outdoor (high contrast) | Source |
|---|---|---|---|---|
| `--bg` | `#101112` | `#F4F5F6` | `#E9EBED` | Black tile, decided charcoal |
| `--surface` | `#1A1B1D` | `#FFFFFF` | `#FFFFFF` | |
| `--surface-2` | `#242628` | `#ECEEF0` | `#F4F5F6` | Brushed greys |
| `--line` | `#3A3D41` | `#C9CDD2` | `#8A8F96` | |
| `--border-control` | `#7C8288` (4.9 / 4.4) | `#6E737A` (4.4 / 4.8) | `#4A4F55` (6.9) | 3:1 needed |
| `--ink` | `#F2F3F4` (17.0 / 15.5) | `#111213` (17.2 / 18.8) | `#000000` (17.6) | |
| `--muted` | `#A3A7AD` (7.8 / 7.1) | `#5A5F66` (5.9 / 6.4) | `#3D4146` (8.6) | |
| `--accent` | `#0099CC` (5.8 / 5.3) | `#00739A` (4.9 / 5.4) | `#004D69` (7.8) | Fit blue; `#0099CC` itself is 3.3:1 on white |
| `--on-accent` | `#000000` (6.4) | `#FFFFFF` (5.4) | `#FFFFFF` (9.3) | |
| `--good` | `#00CC99` (9.1 / 8.3) | `#007A5A` (4.9 / 5.3) | `#004F3C` (8.1) | Teal dot |
| `--warn` | `#FF9900` (8.8 / 8.1) | `#A35600` (4.9 / 5.4) | `#6B3900` (8.0) | Orange dot |
| `--danger` | `#FF4D4D` (5.8 / 5.3) | `#B80000` (6.3 / 6.9) | `#8A0000` (8.4) | Red and dark-red dots |
| `--brand-rise` (new) | gradient `#B80000 → #FF0000 → #FF9900 → #00CC99` | same | same | Dot line; logo, splash, progress accents only, never text |

All text roles pass AA (4.5:1) in dark and light, and AAA (7:1) in outdoor. Outdoor is a light variant
for sunlight on the phone: light grey background with white cards, pure black ink and darker colours; it is offered as a third theme mode
next to dark and light (Part D, question 3).

Zones 1–7, series and connector brand colours stay as they are (A3). Chart colours hard-coded in JS
move onto tokens where they are brand colours; series colours stay with the series tokens.

Presets: **daft** becomes the default. Slate (today's default), Abricot Siena and Material You stay as
choices in Settings, Appearance, unless DJ decides otherwise (Part D, question 1).

### B3. Typography (bundled locally, no CDN)

| Family | Files | Roles |
|---|---|---|
| **Lexend Deca** (OFL 1.1) | One variable woff2 per subset: latin 39.7 KB, latin-ext 34.5 KB (from `@fontsource-variable/lexend-deca`) | Headings, navigation, body, buttons, static numbers in text |
| **Barlow Condensed** (OFL, kept) | 500, 600, 700 as now | Live ride metrics, power/pace/HR readouts, split tables, chart axes, compact tiles; always `tnum` |
| **JetBrains Mono** (OFL) | 400, 500 latin (21 KB each) | Pairing and invite codes, key fingerprints, verification hashes, diagnostic and BLE logs |
| Barlow, Saira | removed | |

Bundle size goes from 272 KB to about 220 KB (latin + latin-ext), all served from the app bundle with
`font-display: swap` and `unicode-range` per subset, so Electron and Android never touch the network.
Vietnamese is not bundled (no locale needs it). The `@font-face` blocks stay in
`packages/ui/css/tokens.css`.

Tokens:

```
--font-text:  'Lexend Deca', system-ui, sans-serif;
--font-num:   'Barlow Condensed', 'Arial Narrow', system-ui, sans-serif;  /* + tnum */
--font-mono:  'JetBrains Mono', ui-monospace, monospace;                  /* new */
--weight-light: 300;  --weight-regular: 400;  --weight-medium: 500;
--weight-bold: 700;   --weight-black: 900;
```

Hierarchy:

| Element | Face, weight, size |
|---|---|
| Page title | Lexend Deca 900, `--text-2xl` |
| Card title, dialog title | Lexend Deca 700, `--text-l` |
| Section label, table header, tab | Lexend Deca 500, `--text-s`, +0.02em |
| Body, form field | Lexend Deca 400, `--text-m` |
| Secondary line, caption, help text | Lexend Deca 300, `--text-m` and up (300 is not used below 16 px on dark) |
| Live hero number (ride screen) | Barlow Condensed 700 `tnum`, `--num-hero` |
| Unit next to a number (`W`, `bpm`, `km/h`) | Lexend Deca 300, about 40 % of the number's size |
| Tile number, table cell | Barlow Condensed 600 `tnum` |
| Code, key, hash | JetBrains Mono 500, +0.04em |

### B4. Icons: Material Symbols Rounded

Source: `@material-symbols/svg-400` (Apache 2.0), `rounded/` folder: 7,892 icons, 3,946 with a
`-fill` twin, all on the `0 -960 960 960` grid. A build script copies only the icons the app names
into one SVG sprite in the bundle, so there is no icon font and no network. Default weight 400 and
optical size 24; filled twins for active states (selected tab, toggle on, radio on).

Rule: Material Symbols Rounded is the only UI icon family. Kept outside it, in a separate `brand/`
part of the sprite: the `df` mark, the rising dot line, connector logos (Strava, intervals.icu,
Garmin) as their owners draw them, and the trainer glyph (no Material equivalent).

Migration table (every glyph found in A5):

| Today | Where | Material Symbols Rounded |
|---|---|---|
| `icon--settings` | sprite, 4 uses | `settings` |
| `icon--home` | sprite | `home` / `home-fill` active |
| `icon--trend` | sprite | `trending_up` |
| `icon--calendar` | sprite | `calendar_month` |
| `icon--menu` | sprite | `menu` |
| `icon--list` | sprite | `list` |
| `icon--play-btn`, `icon--pause-btn`, `icon--stop-btn`, `icon--skip-previous-btn` | sprite | `play_arrow`, `pause`, `stop`, `skip_previous` |
| `icon--watch-btn` | sprite | `timer` |
| `icon--delete` | sprite + `ride-page.js` | `delete` |
| `icon--save-btn` | sprite | `save` |
| `icon--radio-off` / `-on` | sprite, `workout-list.js`, `editor.js` | `radio_button_unchecked` / `radio_button_checked` |
| `icon--options` | sprite, `workout-list.js` | `more_vert` |
| `icon--bluetooth` | sprite, 7 uses | `bluetooth` |
| `icon--file` | sprite | `description` |
| `icon--image` | sprite, unused | removed |
| `icon--toggle--on` / `--off` | sprite, 18 uses each | `toggle_on-fill` / `toggle_off` |
| `icon--sound--mute`, `--down`, `--up` (+ copies at `index.html` 539–557) | sprite + inline | `volume_off`, `volume_down`, `volume_up` |
| add / remove / save / download (workout editor) | inline `index.html` | `add`, `remove`, `save`, `download` |
| ANT+ stick, GPS (device cards) | inline `index.html` | `memory`, `my_location` |
| `icon--lock--close` / `--open` | sprite | `lock` / `lock_open` |
| `icon--strava`, `icon--intervals` | sprite, unused | move to `brand/`, keep |
| device-card chevron ×7 | inline `index.html` | `keyboard_arrow_down` |
| fullscreen enter / exit | `app-fullscreen.js`, `route-map.js`, `ride-chart.js` | `fullscreen` / `fullscreen_exit` |
| close | `route-map.js`, `ride-chart.js` | `close` |
| reset zoom | `ride-chart.js` | `zoom_out` |
| combine charts | `ride-chart.js` | `splitscreen` |
| back | `ride-page.js` ×2 | `arrow_back` |
| share | `ride-page.js` | `share` |
| import .fit | `training-page.js` | `upload_file` |
| edit layout | `training-page.js` | `dashboard` |
| move handle | `layout-editor.js` | `drag_indicator` |
| remove tile | `layout-editor.js` | `close` |
| heart-rate monitor, ANT+ HR | `sensor-icons.js` | `ecg_heart` |
| power meter | `sensor-icons.js` | `bolt` |
| speed / cadence sensor | `sensor-icons.js` | `speed` |
| SmO2 | `sensor-icons.js` | `spo2` |
| core temperature | `sensor-icons.js` | `device_thermostat` |
| Open Bike Control | `sensor-icons.js` | `sports_esports` |
| GPS | `sensor-icons.js` | `location_on` |
| smart trainer | `sensor-icons.js`, `index.html` header | custom glyph in `brand/` (Part D, question 4) |
| 💬 notes | `calendar.js:190`, `feed.js:143` | `chat_bubble` |

Not in Material Symbols Rounded and needed by Phase 8b: a treadmill. `directions_run` and `sprint`
exist; the treadmill would be a second custom glyph.

---

## Part C — Execution plan

Each batch is one commit, stops for a check, and leaves the app working.

### Batch 1 — Vector assets, favicons, Electron icons, Android adaptive icons

- Convert the PDF to SVG, cut out the three artworks, outline the text, clean the paths; derive
  `wordmark`, `mark-small`, `mark-glyph` and `mark-mono` (B1).
- A script (`scripts/brand-icons.mjs`) renders every PNG, `.ico` and `.icns` from the SVGs, so assets
  can be regenerated.
- Replace About card logo, PWA icons and manifest colours, favicons, Electron icons and
  `write-config.cjs`, Android adaptive foreground/background/monochrome, legacy mipmaps, splash.
- Remove Saira's logo use (the font itself goes in Batch 2).

Gate: the safe-zone check renders the Android foreground inside circle, squircle and rounded-square
masks and fails if a dot or letter is cut; favicons inspected at 16 and 32 px; Electron build and
Android debug build pass in CI; `npm run check:visual` on the About card.

Built 2026-12-07: `scripts/brand-icons.mjs` renders every PNG, `.ico` and `.icns` from the SVGs in
`src/images/logo/` and checks the Android safe zone (the mark's box is 54 dp of 108). Two changes from the
plan above: the Android adaptive layers are PNG mipmaps (as before) rather than vector drawables, and the
splash keeps the `splash.png` set, redrawn, rather than moving to the splash-screen API. The visual check
gained `--langs` and 412 px and 1280 px sizes; CI runs it in en, fr and nl.

### Batch 2 — Offline typography and logo palette tokens

- Add Lexend Deca and JetBrains Mono woff2 to `packages/ui/fonts`; remove Barlow and Saira; set the
  font and weight tokens (B3); move the 20 hard-coded weights and the two monospace stacks onto tokens.
- Add the `daft` palette (dark, light, auto, outdoor) as default; keep Slate, Abricot and Material
  You (per question 1); brand-coloured hex in JS onto tokens.
- A contrast script over every role pair in every palette and mode, failing under AA (AAA for
  outdoor text).

Gate: contrast script passes; no `fonts.googleapis.com` or other font request in a network log of
the web build (offline Electron start loads all faces); live ride tiles keep their width while a
simulated ride changes digits (a visual check step measures tile text width over 30 s of simulated
power and fails on any change); `npm run check:visual` on all pages.

Built 2026-12-07: Lexend Deca (variable) and JetBrains Mono in `packages/ui/fonts` with their OFL
licences; Barlow, Saira and the unused `src/fonts` copy removed. The daft palette is the default
(`data-palette` unset), Slate is the old default under `data-palette="slate"`, and outdoor is a fourth
theme mode (DARK → WHITE → OUTDOOR → AUTO), with a light grey background so white cards stand out.
`test/brand-tokens.test.js` checks contrast and the bundled fonts; the visual check now runs outdoor too
and fails when live numbers change width. Chart axes use Barlow Condensed.

### Batch 3 — Icon migration to Material Symbols Rounded

- Add `@material-symbols/svg-400` as a dev dependency and a build step that writes the sprite from a
  list of names; an `icon(name, {fill})` helper in `packages/ui`.
- Migrate every row of the B4 table; remove the 3 unused symbols, the 7 chevron copies, the duplicated
  sound icons and the emoji; move connector logos and the trainer glyph to `brand/`.

Gate: a test fails on any `<svg>` with a `<path>` in `index.html` or `src/views` outside the sprite,
charts and QR codes; a test fails on emoji in markup; `npm run check:visual`.

Built 2026-12-07: `scripts/icon-sprite.mjs` builds the sprite from `src/icons/icons.json` (50 Material
Symbols Rounded names, from the `@material-symbols/svg-400` dev dependency) and `src/icons/brand/`
(trainer, treadmill, df, rise, Strava, intervals.icu); `vite.config.mjs` writes it into `index.html` in
dev and build. Symbols are `icon-NAME`. The stroked header and chart icons now fill. `test/icons.test.js`
fails on a missing or unused icon, an inline icon outside the sprite, or an emoji.

### Batch 4 — Cross-platform visual sweep, theme polish, full regression

- Page-by-page type hierarchy pass (ride, training, plan, progress, analysis, workouts, settings,
  rider menu) with before and after screenshots for DJ.
- Layout check in `en`, `fr` and `nl` at 1280 px and 412 px, dark, light and outdoor (French and Dutch
  labels are longer, and Lexend is wider than Barlow).
- Zone 2 blue next to the accent; daylight check of outdoor mode on the phone.
- Android emulator check of launcher icon, themed icon, splash and status bar (on DJ's machine; no
  Android SDK in the cloud).

Gate: `npm run typecheck`, `npm run build`, Jest, `npm run test:daft`, `npm run test:electron`, Android
unit tests and `npm run check:visual` all pass.

Built 2026-12-07: page titles 900 (`--text-xl` on phones, `--text-2xl` from 600 px), card titles 700
`--text-l`, tabs and table headers 500 with +0.02em, units next to numbers 300. The longer French and
Dutch labels overflowed on phones, so the ride page grid columns are `minmax(0, 1fr)` and the page
header, calendar bar and intervals header wrap. Visual checks run in the cloud session, not on CI
(DJ, 2026-12-07: the Actions artifact storage quota is full).

---

## Part D — Questions before Batch 1 (answered 2026-12-07)

DJ took all four proposals: keep the other palettes with daft as default; offline SVG sprite;
outdoor is a manual toggle, not sensor-driven; custom trainer and treadmill glyphs.


1. **Presets:** keep Slate, Abricot Siena and Material You as choices next to the new daft palette
   (proposed), or make daft the only palette and remove the others?
2. **Icon rendering:** a build-time SVG sprite of only the icons used (proposed: about 60 icons,
   crisp at any size, works offline, no font loading), or the subsetted Material Symbols variable
   font (one file, weight and fill animate, but icons show as text until the font loads and need
   ligature names in markup)?
3. **Theme default:** dark by default on desktop and auto (follow the system) on the phone, with
   outdoor as a third mode the rider picks (proposed); or outdoor switching on by itself from the
   phone's light sensor during an outdoor ride?
4. **Custom glyphs:** draw our own trainer glyph now and a treadmill glyph for Phase 8b, in the
   Material Rounded style (proposed), or use the nearest Material icons (`pedal_bike`,
   `directions_run`) and keep the icon set 100 % Material?
