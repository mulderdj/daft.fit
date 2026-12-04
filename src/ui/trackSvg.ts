import type {
  CoordinatePair,
  PrivacyZone,
  TrackPoint,
} from "../protocol/types";

export interface TrackSvgOptions {
  width?: number;
  height?: number;
  padding?: number;
  strokeWidth?: number;
  privacyZones?: readonly PrivacyZone[];
  ariaLabel?: string;
}

const METERS_PER_DEG_LAT = 111320;

function escapeAttr(value: string): string {
  return value
    .replaceAll("&", "&amp;")
    .replaceAll('"', "&quot;")
    .replaceAll("<", "&lt;")
    .replaceAll(">", "&gt;");
}

function formatNum(value: number): string {
  return Number.isFinite(value) ? value.toFixed(1) : "0.0";
}

/**
 * Extracts [lat, lon] coordinate segments from full TelemetryBlobV1 segments,
 * keeping each segment strictly isolated.
 */
export function telemetrySegmentsToCoords(
  segments: readonly (readonly TrackPoint[])[],
): CoordinatePair[][] {
  const out: CoordinatePair[][] = [];
  for (const seg of segments) {
    const coords: CoordinatePair[] = [];
    for (const pt of seg) {
      if (pt.lat !== null && pt.lon !== null) {
        coords.push([pt.lat, pt.lon]);
      }
    }
    if (coords.length > 0) {
      out.push(coords);
    }
  }
  return out;
}

/**
 * Pure helper rendering segmented GPS tracks into a scaled inline SVG.
 * - Uses one independent `<polyline>` per segment (never connects across redacted gaps).
 * - Applies cos(midLat) equirectangular projection so tracks preserve true aspect ratio.
 * - Renders an explicit "No GPS track" placeholder for indoor/non-spatial activities.
 * - Optionally overlays configured privacy-zone circles for pre-publish confirmation.
 */
export function renderTrackSvg(
  segments: readonly (readonly CoordinatePair[])[],
  options: TrackSvgOptions = {},
): string {
  const width = options.width ?? 320;
  const height = options.height ?? 140;
  const padding = options.padding ?? 14;
  const strokeWidth = options.strokeWidth ?? 2.2;
  const ariaLabel = escapeAttr(options.ariaLabel ?? "Activity route preview");

  const nonEmptySegments = segments.filter((s) => s.length > 0);
  if (nonEmptySegments.length === 0) {
    return (
      `<svg class="track-svg track-svg--empty" viewBox="0 0 ${width} ${height}" ` +
      `role="img" aria-label="No GPS track">` +
      `<rect x="0.5" y="0.5" width="${width - 1}" height="${height - 1}" rx="6" class="track-bg"/>` +
      `<text x="${width / 2}" y="${height / 2}" text-anchor="middle" dominant-baseline="middle" class="track-empty-label">No GPS track</text>` +
      `</svg>`
    );
  }

  let minLat = Number.POSITIVE_INFINITY;
  let maxLat = Number.NEGATIVE_INFINITY;
  let minLon = Number.POSITIVE_INFINITY;
  let maxLon = Number.NEGATIVE_INFINITY;

  for (const seg of nonEmptySegments) {
    for (const [lat, lon] of seg) {
      if (lat < minLat) minLat = lat;
      if (lat > maxLat) maxLat = lat;
      if (lon < minLon) minLon = lon;
      if (lon > maxLon) maxLon = lon;
    }
  }

  const midLat = (minLat + maxLat) / 2;
  const cosLat = Math.max(0.05, Math.cos((midLat * Math.PI) / 180));

  // Include nearby privacy zones in bounds when rendering pre-publish preview
  const relevantZones: PrivacyZone[] = [];
  if (options.privacyZones && options.privacyZones.length > 0) {
    const spanLat = Math.max(0.005, maxLat - minLat);
    const spanLon = Math.max(0.005, maxLon - minLon);
    for (const z of options.privacyZones) {
      const rLat = z.radius_m / METERS_PER_DEG_LAT;
      const rLon = z.radius_m / (METERS_PER_DEG_LAT * cosLat);
      const nearLat =
        z.lat + rLat >= minLat - spanLat * 0.5 &&
        z.lat - rLat <= maxLat + spanLat * 0.5;
      const nearLon =
        z.lon + rLon >= minLon - spanLon * 0.5 &&
        z.lon - rLon <= maxLon + spanLon * 0.5;
      if (nearLat && nearLon) {
        relevantZones.push(z);
        minLat = Math.min(minLat, z.lat - rLat);
        maxLat = Math.max(maxLat, z.lat + rLat);
        minLon = Math.min(minLon, z.lon - rLon);
        maxLon = Math.max(maxLon, z.lon + rLon);
      }
    }
  }

  const projWidth = (maxLon - minLon) * cosLat;
  const projHeight = maxLat - minLat;

  const innerW = Math.max(1, width - padding * 2);
  const innerH = Math.max(1, height - padding * 2);

  const scale =
    projWidth === 0 && projHeight === 0
      ? 1
      : Math.min(
          projWidth > 0 ? innerW / projWidth : innerH / projHeight,
          projHeight > 0 ? innerH / projHeight : innerW / projWidth,
        );

  const drawW = projWidth * scale;
  const drawH = projHeight * scale;
  const offsetX = padding + (innerW - drawW) / 2;
  const offsetY = padding + (innerH - drawH) / 2;

  const projectX = (lon: number): number =>
    offsetX + (lon - minLon) * cosLat * scale;
  const projectY = (lat: number): number =>
    offsetY + (maxLat - lat) * scale;

  const zoneCircles = relevantZones
    .map((z) => {
      const cx = projectX(z.lon);
      const cy = projectY(z.lat);
      const rDeg = z.radius_m / METERS_PER_DEG_LAT;
      const rPx = Math.max(3, rDeg * scale);
      return (
        `<circle cx="${formatNum(cx)}" cy="${formatNum(cy)}" r="${formatNum(rPx)}" ` +
        `class="track-privacy-zone"/>`
      );
    })
    .join("");

  const segmentMarkup = nonEmptySegments
    .map((seg, idx) => {
      if (seg.length === 1) {
        const [lat, lon] = seg[0]!;
        return (
          `<circle cx="${formatNum(projectX(lon))}" cy="${formatNum(projectY(lat))}" ` +
          `r="${formatNum(strokeWidth * 1.4)}" class="track-single-point" data-segment="${idx}"/>`
        );
      }
      const pts = seg
        .map(([lat, lon]) => `${formatNum(projectX(lon))},${formatNum(projectY(lat))}`)
        .join(" ");
      return (
        `<polyline points="${pts}" fill="none" stroke-width="${strokeWidth}" ` +
        `stroke-linecap="round" stroke-linejoin="round" class="track-polyline" data-segment="${idx}"/>`
      );
    })
    .join("");

  // Mark start of first surviving segment and end of last surviving segment
  const firstPt = nonEmptySegments[0]![0]!;
  const lastSeg = nonEmptySegments[nonEmptySegments.length - 1]!;
  const lastPt = lastSeg[lastSeg.length - 1]!;
  const markers =
    `<circle cx="${formatNum(projectX(firstPt[1]))}" cy="${formatNum(projectY(firstPt[0]))}" r="3.2" class="track-start"/>` +
    `<circle cx="${formatNum(projectX(lastPt[1]))}" cy="${formatNum(projectY(lastPt[0]))}" r="3.2" class="track-end"/>`;

  return (
    `<svg class="track-svg" viewBox="0 0 ${width} ${height}" role="img" aria-label="${ariaLabel}">` +
    `<rect x="0.5" y="0.5" width="${width - 1}" height="${height - 1}" rx="6" class="track-bg"/>` +
    zoneCircles +
    segmentMarkup +
    markers +
    `</svg>`
  );
}
