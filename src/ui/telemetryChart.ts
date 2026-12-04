import type { TelemetryBlobV1, TrackPoint } from "../protocol/types";

export interface TelemetryChartOptions {
  width?: number;
  height?: number;
}

interface SeriesDefinition {
  key: "alt_m" | "pwr_w" | "hr_bpm";
  label: string;
  unit: string;
  className: string;
}

const SERIES: readonly SeriesDefinition[] = [
  { key: "alt_m", label: "Elevation", unit: "m", className: "series-elev" },
  { key: "pwr_w", label: "Power", unit: "W", className: "series-power" },
  { key: "hr_bpm", label: "Heart Rate", unit: "bpm", className: "series-hr" },
];

function fmt(n: number): string {
  return Number.isFinite(n) ? n.toFixed(1) : "0.0";
}

function renderSingleSeries(
  segments: readonly (readonly TrackPoint[])[],
  def: SeriesDefinition,
  minT: number,
  maxT: number,
  width: number,
  height: number,
): string | null {
  let minVal = Number.POSITIVE_INFINITY;
  let maxVal = Number.NEGATIVE_INFINITY;
  let sampleCount = 0;

  for (const seg of segments) {
    for (const pt of seg) {
      const val = pt[def.key];
      if (val !== null) {
        sampleCount += 1;
        if (val < minVal) minVal = val;
        if (val > maxVal) maxVal = val;
      }
    }
  }

  if (sampleCount === 0) {
    return null;
  }

  const padX = 8;
  const padY = 10;
  const innerW = Math.max(1, width - padX * 2);
  const innerH = Math.max(1, height - padY * 2);
  const spanT = Math.max(1, maxT - minT);
  const spanVal = maxVal > minVal ? maxVal - minVal : 1;

  const mapX = (t: number): number => padX + ((t - minT) / spanT) * innerW;
  const mapY = (v: number): number =>
    maxVal === minVal
      ? padY + innerH / 2
      : padY + (1 - (v - minVal) / spanVal) * innerH;

  // Build separate <polyline> elements per segment and split on null readings
  const polylines: string[] = [];

  for (let s = 0; s < segments.length; s++) {
    const seg = segments[s]!;
    let currentRun: string[] = [];

    for (const pt of seg) {
      const val = pt[def.key];
      if (val === null) {
        if (currentRun.length >= 2) {
          polylines.push(
            `<polyline points="${currentRun.join(" ")}" fill="none" stroke-width="1.8" class="chart-line ${def.className}" data-segment="${s}"/>`,
          );
        }
        currentRun = [];
        continue;
      }
      currentRun.push(`${fmt(mapX(pt.t))},${fmt(mapY(val))}`);
    }

    if (currentRun.length >= 2) {
      polylines.push(
        `<polyline points="${currentRun.join(" ")}" fill="none" stroke-width="1.8" class="chart-line ${def.className}" data-segment="${s}"/>`,
      );
    } else if (currentRun.length === 1) {
      const [cx, cy] = currentRun[0]!.split(",");
      polylines.push(
        `<circle cx="${cx}" cy="${cy}" r="2.2" class="chart-dot ${def.className}" data-segment="${s}"/>`,
      );
    }
  }

  const minLabel = Math.round(minVal);
  const maxLabel = Math.round(maxVal);

  return (
    `<div class="telemetry-series">` +
    `<div class="telemetry-series-header">` +
    `<span class="telemetry-series-label ${def.className}-text">${def.label}</span>` +
    `<span class="telemetry-series-range">${minLabel} - ${maxLabel} ${def.unit}</span>` +
    `</div>` +
    `<svg class="telemetry-svg" viewBox="0 0 ${width} ${height}" role="img" aria-label="${def.label} chart">` +
    `<rect x="0.5" y="0.5" width="${width - 1}" height="${height - 1}" rx="4" class="chart-bg"/>` +
    polylines.join("") +
    `</svg>` +
    `</div>`
  );
}

/**
 * Renders lightweight stacked SVG charts for elevation, power, and heart rate
 * from verified TelemetryBlobV1 segments, preserving clean gaps across segment cuts.
 */
export function renderTelemetryChart(
  telemetry: TelemetryBlobV1,
  options: TelemetryChartOptions = {},
): string {
  const width = options.width ?? 560;
  const height = options.height ?? 78;

  let minT = Number.POSITIVE_INFINITY;
  let maxT = Number.NEGATIVE_INFINITY;

  for (const seg of telemetry.segments) {
    for (const pt of seg) {
      if (pt.t < minT) minT = pt.t;
      if (pt.t > maxT) maxT = pt.t;
    }
  }

  if (!Number.isFinite(minT) || !Number.isFinite(maxT)) {
    return `<p class="muted">No telemetry samples available.</p>`;
  }

  const rendered = SERIES.map((def) =>
    renderSingleSeries(telemetry.segments, def, minT, maxT, width, height),
  ).filter((block): block is string => block !== null);

  if (rendered.length === 0) {
    return `<p class="muted">No elevation, power, or heart-rate channels recorded.</p>`;
  }

  return `<div class="telemetry-charts">${rendered.join("")}</div>`;
}
