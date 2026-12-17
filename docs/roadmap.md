<!-- audience: maintainer, contributor | sources: DOCS_PLAN.md, .github/workflows/ci.yml | checked: 2026-12-17 -->
# Roadmap

## Open checks

What the code says, but nobody has seen work yet. Until a check here has passed, the docs say "not tested" for it. The steps and what counts as a pass are in [the plan, §1.5](../DOCS_PLAN.md#15-checks-for-every-unverified-item), under the same number.

When you run a check, write the date, the version and what you saw in **Result**.

### Commands and builds

| # | Check | State | Result |
|---|---|---|---|
| V1 | All automatic gates | passed | 2026-12-16, `dc055cd`: every CI job on `main` |
| V1b | Visual check in English, French and Dutch | passed | 2026-12-16, `dc055cd`: CI on `main` |
| V2a | Release APK declares the local network permission | passed | 2026-12-17, 0.2.3 with PR 0.2: in `aapt2 dump permissions` of a release build |
| V3 | Garmin and intervals.icu from a browser | open | |
| V4 | Wipe the desktop app | open | |
| V5 | User guide against the app | open | |

### Phone and computer

| # | Check | State | Result |
|---|---|---|---|
| V2 | Pairing on Android 17 | open | |
| V7 | Pairing and sync over Wi-Fi with the packaged desktop app | open | |
| V7b | The server on the phone, as a device test | open | |
| V8 | Windows | open | |
| V9 | Hotspot and Tailscale | open | |
| V10 | GPS on desktop | open | |
| V11 | Outdoor ride with the screen off, with live beacon | open | |
| V12 | Android status bar, launcher icon and splash | open | |
| V23 | Backup and restore on another platform | open | |
| V24 | Background work on Android with the app closed | open | |

### Hardware

| # | Check | State | Result |
|---|---|---|---|
| V13a | FTMS trainer | open | |
| V13b | Tacx trainer without FTMS | open | |
| V13c | Each kind of sensor | open | |
| V13d | Treadmill, foot pod, Stryd | open | |
| V13e | ANT+ | not now | ANT+ can't be reached in the app |

### Servers and outside services

| # | Check | State | Result |
|---|---|---|---|
| V14 | Own relay takes every kind of event | open | |
| V15 | Own Blossom server: upload, fetch, delete, size | open | |
| V16 | Web app served by the relay stack | open | |
| V17 | Garmin with a real account | open | |
| V18 | intervals.icu with a real account, both ways | open | |
| V19 | Terms of the map providers | open | |
| V20 | Terms of Garmin and intervals.icu | open | |
| V21 | Limits of the suggested relays and file servers | open | |
| V22 | The Gemini voice model is still offered | open | |

## Open work

- On Android 17, a relay or file server on the rider's own network probably needs the local network permission too, and only connecting a computer asks for it. Look at it with V2.

Until the last batch of [the plan](../DOCS_PLAN.md), open work is still in the [roadmap of November 2026](superpowers/roadmap-2026-11.md).
