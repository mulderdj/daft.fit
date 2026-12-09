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
/** file: the default of "Include the ride file"; notes: the rider's own notes (circles only). wellness and plan are not used yet. */
export type ShareCategory = "power" | "hr" | "load" | "gps" | "file" | "notes" | "wellness" | "plan";
export type CategorySwitches = Record<ShareCategory, boolean>;

export interface PrivacyZone { lat: number; lon: number; radiusM: number }

export interface ShareSettings {
  defaultAudience: ShareAudience;
  categories: { circle: CategorySwitches; public: CategorySwitches };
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
}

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
  return out;
}

export interface RedactedRide {
  audience: Exclude<ShareAudience, "private">;
  summary: SharedSummary;
  samples: SampleToShare[];
  hasRoute: boolean;
}

export const SHARE_TRIM_DEFAULT_M = 300;
export const SHARE_TRIM_MAX_M = 2000;
export const SHARE_MAX_ZONES = 10;
const ZONE_MIN_M = 100;
const ZONE_MAX_M = 5000;

export const SHARE_CATEGORIES: readonly ShareCategory[] = ["power", "hr", "load", "gps", "file", "notes", "wellness", "plan"];
const SPORTS = new Set(["cycling", "running", "swimming", "walking", "hiking", "rowing", "skiing", "multisport", "other"]);

export function defaultShareSettings(): ShareSettings {
  return {
    defaultAudience: "private",
    categories: {
      circle: { power: true, hr: true, load: true, gps: false, file: true, notes: false, wellness: false, plan: false },
      public: { power: false, hr: false, load: false, gps: false, file: false, notes: false, wellness: false, plan: false },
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
  const audience = ["private", "circle", "public"].includes(v.defaultAudience) ? v.defaultAudience : d.defaultAudience;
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
      if (k > 0) {
        const a = samples[order[k - 1]], b = samples[order[k]];
        d += haversineM(a.lat as number, a.lon as number, b.lat as number, b.lon as number);
      }
      if (d >= trimM) break;
      keep[order[k]] = false;
    }
  };
  if (trimM > 0) {
    along(idx);
    along([...idx].reverse());
  }
  for (const i of idx) {
    const s = samples[i];
    if (zones.some((z) => haversineM(z.lat, z.lon, s.lat as number, s.lon as number) <= z.radiusM)) keep[i] = false;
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
  const sport = SPORTS.has(String(ride.sport ?? "").toLowerCase()) ? String(ride.sport).toLowerCase() : "cycling";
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

  const list = samples.filter((x) => x && num(x.t) !== null);
  const mask = cats.gps ? routeMask(list, s.trimM, s.zones) : list.map(() => false);
  const out = list.map((x, i) => {
    const o: SampleToShare = { t: x.t };
    for (const k of ["cadence", "speed", "distance"] as const) if (num(x[k]) !== null) o[k] = x[k];
    if (cats.power && num(x.power) !== null) o.power = x.power;
    if (cats.hr && num(x.heartRate) !== null) o.heartRate = x.heartRate;
    if (mask[i]) {
      o.lat = x.lat;
      o.lon = x.lon;
      if (num(x.altitude) !== null) o.altitude = x.altitude;
    }
    return o;
  });
  return { audience, summary, samples: out, hasRoute: mask.some(Boolean) };
}
