# Running metrics: what they are, how to compute them, what the rider's watch records

Date: 2026-11-24. For roadmap subproject 13 (running). Research only; no code yet.

## 1. What the rider's Garmin runs contain

Checked on two of the rider's 33 Garmin runs (Personal API download, decoded with the app's FIT reader):

| Per second (record) | FIT field | Unit | Present |
|---|---|---|---|
| Speed | `enhanced_speed` | m/s | yes |
| Elevation (barometric) | `enhanced_altitude` | m | yes |
| Distance, GPS position | `distance`, `position_lat/long` | m, semicircles | yes |
| Heart rate | `heart_rate` | bpm | yes |
| Cadence | `cadence` + `fractional_cadence` | **strides**/min (× 2 = steps/min) | yes (≈ 86 → 172 spm) |
| Running power (Garmin, wrist) | `power` | W | yes (≈ 350–370 W) |
| Step length | `step_length` | mm | yes (≈ 1.16–1.23 m) |
| Ground contact time | `stance_time` | ms | yes (≈ 245–255 ms) |
| Vertical oscillation | `vertical_oscillation` | mm | yes (≈ 91–94 mm) |
| Vertical ratio | `vertical_ratio` | % | yes (≈ 7.6–8.0 %) |
| GCT balance | `stance_time_balance` | % | **no** (invalid value: needs an HRM-Pro / HRM 600 chest strap) |

The session also holds averages (power, normalized power, GCT, VO, VR, step length, ascent, calories). Garmin's own training stress is not filled (invalid). Grade-adjusted pace isn't in the file: we compute it.

**Note:** Garmin's running power includes air resistance and reads higher than Stryd's; power-based numbers are only comparable within one device family.

## 2. The metrics

### Pace and grade-adjusted pace (GAP)
- **Pace** = 1 / speed (min/km). Smooth speed over 5–10 s; GPS speed is noisy.
- **GAP**: the flat-ground pace with the same effort. Grade from elevation over distance, smoothed (e.g. a 30–50 m window; barometric elevation is available).
- **Minetti (2002)**, energy cost of running per kg per metre:
  `Cr(g) = 155.4g⁵ − 30.4g⁴ − 43.3g³ + 46.3g² + 19.5g + 3.6` (g = grade as a fraction; 3.6 J/kg/m on the flat).
  GAP factor = `Cr(g) / Cr(0)`; GAP speed = speed × factor. Cheapest grade ≈ −10 %.
- **Strava (2017)** replaced the energy model with one fitted to heart rate: it gives less benefit to steep downhills (below about −20 % the adjustment stops growing). intervals.icu has its own model.
- **Proposal:** Minetti with smoothed grade, clamped to ±30 %, and a floor on the downhill benefit (Strava's finding). Check it against Strava/intervals.icu GAP on the rider's hilly runs (La Buisse) before trusting it.

### Training load for runs
- **rTSS** (TrainingPeaks): like TSS, with **Normalized Graded Pace** (NGP: GAP speed, 30 s rolling, 4th-power mean, as NP) against **threshold pace** (the fastest pace sustainable for about an hour):
  `IF = NGP speed / threshold speed`, `rTSS = hours × IF² × 100`.
- **Power-based** (Stryd RSS): `RSS = 100 × hours × (power / CP)^K`, summed per second; K is not published (forums quote ≈ 2.4). Only sensible with one power source.
- **hrTSS**: what the app already uses for runs (heart rate against the running threshold).
- **Proposal:** rTSS from NGP as the run's load (pace is always there outdoors); hrTSS when there's no GPS (treadmill without speed); keep power-based load for later.

### Thresholds and the rider model (subproject 6, running side)
- **Critical speed (CS) and D′**: the distance–time model `d = CS · t + D′` fitted to 2–4 best efforts between about 3 and 20 minutes (linear regression of distance on time). CS ≈ the highest sustainable steady state; D′ = the distance that can be run above it (the running W′).
- **Threshold pace** ≈ CS, or the best 30–60 min GAP; **running threshold heart rate** already comes from Garmin.
- **D′ balance** during a run: like W′bal, with speed above CS spending D′.
- Best efforts from GAP (not raw pace), so hills don't hide fitness; intervals.icu works the same way.

### Efficiency and durability
- **Efficiency factor (running)**: NGP speed (m/min) ÷ average heart rate (Friel). Higher = fitter, at the same heart rate.
- **Decoupling (Pa:HR)**: GAP speed per heartbeat, second half against first, as on the bike (steady runs ≥ 45 min, first 10 min left out).
- **Running effectiveness** (with power): speed (m/s) ÷ (power / kg); typically about 0.9–1.05; higher = more speed per watt.
- **Durability**: pace or power at the same heart rate after an hour, or late-run GAP against the start.

### Running dynamics (form)
- Cadence (steps/min), step length, ground contact time, vertical oscillation, vertical ratio (VO ÷ step length), GCT balance (strap only).
- Garmin's reference bands (percentiles of Garmin runners, from the Forerunner 965 manual):

  | Band | Cadence | GCT | VO (chest) | VR (chest) |
  |---|---|---|---|---|
  | Purple (> 95 %) | > 183 spm | < 218 ms | < 6.4 cm | < 6.1 % |
  | Blue (70–95 %) | 174–183 | 218–248 | 6.4–8.1 | 6.1–7.4 % |
  | Green (30–69 %) | 164–173 | 249–277 | 8.2–9.7 | 7.5–8.6 % |
  | Orange (5–29 %) | 153–163 | 278–308 | 9.8–11.5 | 8.7–10.1 % |
  | Red (< 5 %) | < 153 | > 308 | > 11.5 | > 10.1 % |

  GCT balance: green 50.7 % L–50.7 % R, orange to 52.2 %, red beyond.
- Most useful as **trends** and **within a run** (form fading late), and against pace (GCT and cadence change with speed).

### Splits, zones, best efforts
- Splits per km (pace, GAP, heart rate, cadence, ascent) and laps.
- Pace zones from threshold pace; heart-rate zones from the running threshold (already); power zones from running CP.
- Best efforts at 400 m, 1 km, 1 mile, 5 km, 10 km, half: fastest segments, raw and GAP.

### Treadmill (indoor)
- No GPS: speed from the treadmill (FTMS Treadmill Data) or a foot pod (RSC); grade from the treadmill's incline, so GAP and NGP still work.
- Treadmill speed calibration varies; a foot pod or Stryd is usually closer. A setting for "treadmill speed is off by x %" helps.

## 3. Proposal for a first version (run analysis on the activity page)

1. Read the running fields from the FIT (above) into samples; cadence in steps/min.
2. Pace, GAP, NGP; splits per km; laps.
3. Run load: rTSS from NGP and threshold pace (from CS or the best 30-min GAP), hrTSS as the fallback.
4. Heart-rate zones (running threshold), pace zones, decoupling and efficiency factor.
5. Running dynamics: averages, the Garmin bands, and how they change over the run.
6. Best efforts (GAP) and, from them, CS and D′ (with the rider model, 6).

Open questions: which GAP model to trust on steep trail descents (check on the rider's trail runs); whether to show Garmin's power at all (device-specific); the threshold pace source until CS can be fitted.

## 4. Progress over weeks and months (added 2026-12-01)

What the Progress page tracks for running, and why (src/training/run-progress.js).

- **Aerobic fitness at a fixed heart rate.** Efficiency factor (NGP or GAP speed in m/min ÷ average heart rate) per run with a 28-day mean (TrainingPeaks). A per-run **efficiency score** after COROS: a line of heart rate against GAP speed through the runs of the 42 days before predicts the heart rate for this run's pace; score = predicted ÷ actual × 100 (above 100: easier than usual). Heat, illness and fatigue lower it without fitness lost, so read the 28-day line. A separate MAF test isn't needed: the score covers it on every easy run.
- **Performance estimate.** Effective VDOT per run (Runalyze): Daniels' oxygen cost of the run's GAP pace, `VO2 = −4.60 + 0.182258 v + 0.000104 v²` (v in m/min), divided by the share of VO2max its heart rate stands for, `(HR/HRmax − 0.2812) ÷ 0.7085` (Swain et al. 1994); HRmax = the highest run maximum of the year. Weekly value = duration-weighted mean over 30 days, × a correction from the best all-out run of the year (best effort VDOT ÷ that run's effective VDOT, kept within 0.85–1.10). VDOT of an effort: `VO2(v) ÷ (0.8 + 0.1894393 e^(−0.012778 t) + 0.2989558 e^(−0.1932605 t))`, t in minutes (Daniels & Gilbert 1979); race predictions invert it.
- **Critical speed and D′ over time** from best GAP efforts of 3–20 min in a rolling 8-week window (d = CS·t + D′); only with efforts spanning 3–10 min and a plausible D′ (30–600 m), so easy running alone gives none. **Pace curve**: best GAP speed per duration, last 6 weeks against ever (intervals.icu does the same).
- **Threshold-pace prompt** on the Running card when the estimate (heart rate against GAP at the running threshold heart rate) is more than 3 % from the set pace, as the FTP card does for cycling (TrainingPeaks suggests a new threshold when the best 45-min pace beats it). Threshold pace drives rTSS, so a stale one skews running load.
- **Race readiness: marathon shape** (Runalyze; no science behind it, they say so): 2/3 weekly km over 26 weeks against VDOT^1.135, 1/3 long runs over 13 km in the last 70 days against `12·ln(VDOT/4) − 5` km. Needed: 17 % for 10 km, 42.5 % half, 100 % marathon. Shown as "trained for it %" beside each prediction rather than slowing the prediction.
- **Durability:** pace:HR decoupling on runs of 45 min or more, as a trend (under 5 % is good; lower decoupling went with better marathons in Strava data, Sports Med 2022).
- **Load and injury risk.** Running fitness and fatigue (42/7-day) from run load only. **Single-run spike** (Nielsen et al., BJSM, 5,205 runners): a run more than 10 % longer than the longest of the 30 days before raised overuse injuries by 64 %; better evidence than the 10 % weekly rule or the acute:chronic workload ratio (Damsted et al. review: very limited evidence for either). **Consistency:** weeks with a run, runs a week, longest break (Runalyze: 7+ days off cost 5–8 % on marathon time).
- **Form trends at a matched pace.** Cadence and ground contact change with speed, so each run's value is moved along the line all runs of the year draw against speed, to the median speed; the 28-day mean then shows form changing, not pace. Garmin's colour bands (section 2) say where you stand against other runners, not whether you improve; the card shows the band of the current 28-day value. Garmin's own Running Economy needs a Forerunner 970 and HRM 600.

Not built: hot-day flags (no weather data yet), late-run pace against the first 30 minutes (decoupling covers most of it).

## Sources
- Minetti et al. 2002, J Appl Physiol 93(3):1039–1046 (cost of running on slopes); summaries: fellrnr.com/wiki/Grade_Adjusted_Pace, aaron-schroeder.github.io/reverse-engineering/grade-adjusted-pace.html.
- Strava Engineering, "Improving Grade Adjusted Pace" (2017) and "An Improved GAP Model" (medium.com/strava-engineering).
- TrainingPeaks: "Running Training Stress Score (rTSS) Explained"; "Training Stress Scores (TSS) Explained" (NGP, IF).
- Stryd: "Running Stress Score" (blog.stryd.com, 2017) and help.stryd.com (RSS, critical power).
- "The Measurement and Application of Critical Speed and D′ in Running: A Scoping Review" (PMC13388421); intervals.icu forum, "Towards Grade Adjusted Best Paces and CS/D′ Computation".
- Garmin Forerunner 965 manual, "Running Dynamics" (definitions and colour bands).
- intervals.icu forum, "Working on advanced running metrics (GCT, VO, VR, step length)".
- TrainingPeaks, "The Efficiency Factor in Running"; "Aerobic Endurance and Decoupling"; "Determining Functional Threshold Pace".
- COROS, "How to use the Efficiency Score"; Garmin, "Running Economy" (Forerunner 970 / HRM 600).
- Runalyze glossary and blog: "Marathon shape", "Understanding the calculations" (effective VO2max, prognosis).
- Daniels & Gilbert, Oxygen Power (1979) (VDOT); Swain et al. 1994, Med Sci Sports Exerc 26(1):112 (%HRmax and %VO2max).
- Sports Med 2022, doi:10.1007/s40279-022-01680-5 (critical speed, D′ and decoupling from Strava marathon training data).
- Nielsen et al., BJSM (single-session spikes and running injury, Garmin-RUNSAFE); Damsted et al. 2018, IJSPT (review: training load change and injury); Dutch cohort, Sports Med 2021 (ACWR).
