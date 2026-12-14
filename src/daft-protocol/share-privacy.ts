// What a shared ride may carry (Phase 9): the rider's share settings and the
// one redact step every shared ride goes through, for every audience, before
// it is encrypted, uploaded or signed.
//
// Defaults: nothing leaves (Private). A circle gets the summary with power,
// heart rate and training load (TSS), and the ride file; Public gets the
// summary only. Each circle can have its own switches (share-circles.js).
// The rider's own notes go only to a circle, and only when switched on. The GPS route is off everywhere
// until the rider turns it on, and then the first and last `trimM` metres and
// everything inside a privacy zone are cut. A ride's summary is always shared
// once the rider shares it; the rest goes only where its switch is on.

export type ShareAudience = "private" | "circle" | "public";
/**
 * file: the default of "Include the ride file"; notes: the rider's own notes (circles only).
 * In the file, each stream has its own switch: cadence; speed (speed and distance); elevation
 * (altitude, also without the route); laps (laps and the workout followed); dynamics (running
 * dynamics); sensors (temperature, muscle oxygen, breathing, left/right balance).
 * thresholds: FTP, CP and W′, threshold heart rate and pace, so others see zones, IF and W′bal.
 * gear: the bike or shoes ridden. wellness and plan are not used yet.
 */
export type ShareCategory = "power" | "hr" | "load" | "gps" | "file" | "notes" | "wellness" | "plan"
  | "cadence" | "speed" | "elevation" | "laps" | "dynamics" | "sensors" | "thresholds" | "gear";
export type CategorySwitches = Record<ShareCategory, boolean>;

export interface PrivacyZone { lat: number; lon: number; radiusM: number }

export interface ShareSettings {
  /** mutual: the riders who follow each other (the default once the rider has a relay: share-posts.js) */
  defaultAudience: ShareAudience | "mutual";
  /** mutual: the hidden circle of mutual followers, its own column (share-circles.js categoriesOf) */
  categories: { circle: CategorySwitches; mutual: CategorySwitches; public: CategorySwitches };
  zones: PrivacyZone[];
  trimM: number;
}

/** A ride as the app knows it, before redaction. */
export interface RideToShare {
  sport?: string | null;
  name?: string | null;
  startMs: number;
  durationS: number;
  distanceM?: number | null;
  elevationGainM?: number | null;
  avgPowerW?: number | null;
  normalizedPowerW?: number | null;
  avgHrBpm?: number | null;
  maxHrBpm?: number | null;
  tss?: number | null;
  notes?: string | null;
  /** seconds from the start, as training/fit-records.js reads them */
  laps?: { start: number; end: number; trigger?: string | null }[];
  pauses?: { start: number; end: number }[];
  thresholds?: SharedThresholds | null;
  gear?: string | null;
}
/** What zones, IF and W′bal are worked out from. */
export interface SharedThresholds { ftpW?: number; cpW?: number; wPrimeJ?: number; lthrBpm?: number; paceSPerKm?: number }
/** running dynamics, in the file only with `dynamics` on */
export const DYNAMICS_KEYS = ["stanceTime", "verticalOscillation", "stepLength", "verticalRatio", "stanceTimeBalance"] as const;
/** other sensors, in the file only with `sensors` on */
export const SENSOR_KEYS = ["leftRightBalance", "smo2", "thb", "coreTemperature", "temperature", "respirationRate"] as const;

/** One sample, 1 s apart, `t` in seconds from the start (training/fit-records.js shape). */
export interface SampleToShare {
  t: number;
  power?: number | null;
  heartRate?: number | null;
  cadence?: number | null;
  speed?: number | null;
  distance?: number | null;
  altitude?: number | null;
  lat?: number | null;
  lon?: number | null;
  [extra: string]: number | null | undefined;
}

export interface SharedSummary {
  sport: string;
  name: string;
  startMs: number;
  durationS: number;
  distanceM: number | null;
  elevationGainM: number | null;
  avgPowerW?: number | null;
  normalizedPowerW?: number | null;
  avgHrBpm?: number | null;
  maxHrBpm?: number | null;
  tss?: number | null;
  notes?: string;
  thresholds?: SharedThresholds;
  gear?: string;
}

export const SHARE_NOTES_MAX = 2000;

/** Checks a summary someone else shared, field by field; null when it isn't one. */
export function readSharedSummary(value: unknown): SharedSummary | null {
  const v = (value && typeof value === "object" ? value : {}) as Record<string, unknown>;
  const startMs = num(v.startMs), durationS = num(v.durationS);
  if (startMs === null || startMs < 0 || startMs > 8.64e15 || durationS === null || durationS < 0) return null;
  const out: SharedSummary = {
    sport: SPORTS.has(String(v.sport)) ? String(v.sport) : "other",
    name: typeof v.name === "string" ? v.name.trim().slice(0, 120) : "",
    startMs, durationS, distanceM: num(v.distanceM), elevationGainM: num(v.elevationGainM),
  };
  for (const k of ["avgPowerW", "normalizedPowerW", "avgHrBpm", "maxHrBpm", "tss"] as const) {
    const n = num(v[k]);
    if (n !== null) out[k] = n;
  }
  if (typeof v.notes === "string" && v.notes.trim()) out.notes = v.notes.trim().slice(0, SHARE_NOTES_MAX);
  const th = readThresholds(v.thresholds);
  if (th) out.thresholds = th;
  if (typeof v.gear === "string" && v.gear.trim()) out.gear = v.gear.trim().slice(0, 80);
  return out;
}

/** Thresholds checked field by field, within what a body does; null when none is left. */
function readThresholds(value: unknown): SharedThresholds | null {
  const v = (value && typeof value === "object" ? value : {}) as Record<string, unknown>;
  const out: SharedThresholds = {};
  const keep = (k: keyof SharedThresholds, min: number, max: number) => {
    const n = num(v[k]);
    if (n !== null && n >= min && n <= max) out[k] = Math.round(n);
  };
  keep("ftpW", 30, 2500); keep("cpW", 30, 2500); keep("wPrimeJ", 1000, 100_000); keep("lthrBpm", 60, 230); keep("paceSPerKm", 90, 1200);
  return Object.keys(out).length ? out : null;
}

export interface RedactedRide {
  audience: Exclude<ShareAudience, "private">;
  summary: SharedSummary;
  samples: SampleToShare[];
  hasRoute: boolean;
  /** seconds from the start; laps only with `laps` on, pauses always (they are time, not a place) */
  laps: { start: number; end: number; trigger?: string | null }[];
  pauses: { start: number; end: number }[];
}

export const SHARE_TRIM_DEFAULT_M = 300;
export const SHARE_TRIM_MAX_M = 2000;
export const SHARE_MAX_ZONES = 10;
const ZONE_MIN_M = 100;
const ZONE_MAX_M = 5000;

export const SHARE_CATEGORIES: readonly ShareCategory[] = ["power", "hr", "load", "gps", "file", "notes", "wellness", "plan",
  "cadence", "speed", "elevation", "laps", "dynamics", "sensors", "thresholds", "gear"];
const SPORTS = new Set(["cycling", "running", "swimming", "walking", "hiking", "rowing", "skiing", "multisport", "other"]);

/**
 * A ride's sport as shared. The app calls a run "run" (and Garmin "trail_running",
 * "treadmill_running", "virtual_ride", …): each goes to its family, so a shared run
 * stays a run (its cadence in steps, its pace). No sport at all: a ride, as before.
 */
export function shareSport(value: unknown): string {
  const v = String(value ?? "").toLowerCase().trim();
  if (!v) return "cycling";
  if (SPORTS.has(v)) return v;
  if (/run|jog/.test(v)) return "running";
  if (/walk/.test(v)) return "walking";
  if (/hik/.test(v)) return "hiking";
  if (/swim/.test(v)) return "swimming";
  if (/row/.test(v)) return "rowing";
  if (/ski/.test(v)) return "skiing";
  if (/cycl|bik|ride/.test(v)) return "cycling";
  return "other";
}

export function defaultShareSettings(): ShareSettings {
  return {
    defaultAudience: "private",
    categories: {
      // cadence, speed, elevation and laps went with every file before they had switches
      circle: { power: true, hr: true, load: true, gps: false, file: true, notes: false, wellness: false, plan: false,
        cadence: true, speed: true, elevation: false, laps: true, dynamics: true, sensors: false, thresholds: false, gear: false },
      // riders who follow each other: less than a training circle (no route, no notes or wellness)
      mutual: { power: true, hr: true, load: true, gps: false, file: true, notes: false, wellness: false, plan: false,
        cadence: true, speed: true, elevation: false, laps: false, dynamics: false, sensors: false, thresholds: false, gear: false },
      public: { power: false, hr: false, load: false, gps: false, file: false, notes: false, wellness: false, plan: false,
        cadence: true, speed: true, elevation: false, laps: false, dynamics: false, sensors: false, thresholds: false, gear: false },
    },
    zones: [],
    trimM: SHARE_TRIM_DEFAULT_M,
  };
}

/**
 * Switches over `base`. An older version had one switch for power, heart rate
 * and TSS (powerHr); it still sets all three.
 */
export function shareSwitches(value: unknown, base: CategorySwitches): CategorySwitches {
  const v = (value && typeof value === "object" ? value : {}) as Record<string, unknown>;
  const out = { ...base };
  if (typeof v.powerHr === "boolean") out.power = out.hr = out.load = v.powerHr;
  for (const c of SHARE_CATEGORIES) if (typeof v[c] === "boolean") out[c] = v[c] as boolean;
  return out;
}
const switches = shareSwitches;

const num = (x: unknown): number | null => (typeof x === "number" && Number.isFinite(x) ? x : null);

/** Cleans stored or typed settings; anything unreadable falls back to the private default. */
export function normalizeShareSettings(value: unknown): ShareSettings {
  const d = defaultShareSettings();
  const v = (value && typeof value === "object" ? value : {}) as Record<string, any>;
  const audience = ["private", "mutual", "circle", "public"].includes(v.defaultAudience) ? v.defaultAudience : d.defaultAudience;
  const zones: PrivacyZone[] = [];
  for (const z of Array.isArray(v.zones) ? v.zones : []) {
    const lat = num(z?.lat), lon = num(z?.lon), r = num(z?.radiusM);
    if (lat === null || lon === null || r === null || Math.abs(lat) > 90 || Math.abs(lon) > 180) continue;
    if (zones.length >= SHARE_MAX_ZONES) break;
    zones.push({ lat, lon, radiusM: Math.min(ZONE_MAX_M, Math.max(ZONE_MIN_M, r)) });
  }
  const trim = num(v.trimM);
  return {
    defaultAudience: audience,
    categories: {
      circle: switches(v.categories?.circle, d.categories.circle),
      mutual: switches(v.categories?.mutual, d.categories.mutual),
      public: switches(v.categories?.public, d.categories.public),
    },
    zones,
    trimM: trim === null ? d.trimM : Math.min(SHARE_TRIM_MAX_M, Math.max(0, Math.round(trim))),
  };
}

export function haversineM(aLat: number, aLon: number, bLat: number, bLon: number): number {
  const R = 6371008.8;
  const rad = Math.PI / 180;
  const dLat = (bLat - aLat) * rad;
  const dLon = (bLon - aLon) * rad;
  const s = Math.sin(dLat / 2) ** 2 + Math.cos(aLat * rad) * Math.cos(bLat * rad) * Math.sin(dLon / 2) ** 2;
  return 2 * R * Math.asin(Math.min(1, Math.sqrt(s)));
}

const hasFix = (s: SampleToShare) => num(s.lat) !== null && num(s.lon) !== null && !(s.lat === 0 && s.lon === 0);

/**
 * Which samples keep their position: not within `trimM` of the first or last
 * fix (measured along the route), not inside a zone, and none at all when
 * fewer than two fixes are left.
 */
function routeMask(samples: SampleToShare[], trimM: number, zones: PrivacyZone[]): boolean[] {
  const keep = samples.map(hasFix);
  const idx = samples.flatMap((s, i) => (keep[i] ? [i] : []));
  const along = (order: number[]) => {
    let d = 0;
    for (let k = 0; k < order.length; k++) {
      const curr = order[k];
      if (curr === undefined) continue;
      if (k > 0) {
        const prev = order[k - 1];
        const a = prev !== undefined ? samples[prev] : undefined;
        const b = samples[curr];
        if (a && b) d += haversineM(a.lat as number, a.lon as number, b.lat as number, b.lon as number);
      }
      if (d >= trimM) break;
      keep[curr] = false;
    }
  };
  if (trimM > 0) {
    along(idx);
    along([...idx].reverse());
  }
  for (const i of idx) {
    const s = samples[i];
    if (s && zones.some((z) => haversineM(z.lat, z.lon, s.lat as number, s.lon as number) <= z.radiusM)) keep[i] = false;
  }
  if (keep.filter(Boolean).length < 2) return keep.map(() => false);
  return keep;
}

/**
 * The only way a ride leaves the device. Returns null for Private. Fields the
 * audience may not see are left out, not zeroed; with GPS on, altitude goes
 * with the position it belongs to.
 */
export function redactForShare(
  ride: RideToShare,
  samples: readonly SampleToShare[],
  audience: ShareAudience,
  settings: ShareSettings,
): RedactedRide | null {
  if (audience === "private") return null;
  const s = normalizeShareSettings(settings);
  const cats = s.categories[audience];
  const sport = shareSport(ride.sport);
  const round = (x: unknown) => (num(x) === null ? null : Math.round(x as number));
  const summary: SharedSummary = {
    sport,
    name: String(ride.name ?? "").trim().slice(0, 120),
    startMs: Math.round(ride.startMs),
    durationS: Math.max(0, Math.round(ride.durationS)),
    distanceM: round(ride.distanceM),
    elevationGainM: round(ride.elevationGainM),
  };
  if (cats.power) {
    summary.avgPowerW = round(ride.avgPowerW);
    summary.normalizedPowerW = round(ride.normalizedPowerW);
  }
  if (cats.hr) {
    summary.avgHrBpm = round(ride.avgHrBpm);
    summary.maxHrBpm = round(ride.maxHrBpm);
  }
  if (cats.load) summary.tss = round(ride.tss);
  const notes = typeof ride.notes === "string" ? ride.notes.trim().slice(0, SHARE_NOTES_MAX) : "";
  if (audience === "circle" && cats.notes && notes) summary.notes = notes;
  if (cats.thresholds) {
    // only the thresholds of what is shared: no FTP without power, no threshold heart rate without it
    const th = readThresholds({ ...ride.thresholds, ...(cats.power ? {} : { ftpW: null, cpW: null, wPrimeJ: null }), ...(cats.hr ? {} : { lthrBpm: null }) });
    if (th) summary.thresholds = th;
  }
  const gear = typeof ride.gear === "string" ? ride.gear.trim().slice(0, 80) : "";
  if (cats.gear && gear) summary.gear = gear;

  const list = samples.filter((x) => x && num(x.t) !== null);
  const mask = cats.gps ? routeMask(list, s.trimM, s.zones) : list.map(() => false);
  const copy = (o: SampleToShare, x: SampleToShare, keys: readonly string[]) => { for (const k of keys) if (num(x[k]) !== null) o[k] = x[k]; };
  const out = list.map((x, i) => {
    const o: SampleToShare = { t: x.t };
    if (cats.cadence) copy(o, x, ["cadence"]);
    if (cats.speed) copy(o, x, ["speed", "distance"]);
    if (cats.power) copy(o, x, ["power"]);
    if (cats.hr) copy(o, x, ["heartRate"]);
    if (cats.dynamics) copy(o, x, DYNAMICS_KEYS);
    if (cats.sensors) copy(o, x, SENSOR_KEYS);
    // altitude goes where the position goes; without the route, everywhere with its own switch.
    // Never in the cut start and finish: a height there narrows down where it is.
    if (cats.gps ? mask[i] : cats.elevation) copy(o, x, ["altitude"]);
    if (mask[i]) {
      o.lat = x.lat;
      o.lon = x.lon;
    }
    return o;
  });
  const span = (p: unknown) => {
    const v = (p && typeof p === "object" ? p : {}) as Record<string, unknown>;
    const a = num(v.start), b = num(v.end);
    return a !== null && b !== null && b > a && a >= 0 ? { start: Math.round(a), end: Math.round(b) } : null;
  };
  const pauses = (ride.pauses ?? []).map(span).filter((p): p is { start: number; end: number } => p !== null);
  const laps = !cats.laps ? [] : (ride.laps ?? []).map((l) => {
    const p = span(l);
    return p ? { ...p, trigger: typeof l.trigger === "string" ? l.trigger.slice(0, 40) : null } : null;
  }).filter((l): l is { start: number; end: number; trigger: string | null } => l !== null);
  return { audience, summary, samples: out, hasRoute: mask.some(Boolean), laps, pauses };
}
