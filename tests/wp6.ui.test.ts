import { describe, expect, it } from "vitest";
import type { TelemetryBlobV1 } from "../src/protocol/types";
import { renderTelemetryChart } from "../src/ui/telemetryChart";
import { renderTrackSvg, telemetrySegmentsToCoords } from "../src/ui/trackSvg";

describe("WP6 — Pure UI SVG Renderers (Segmented Tracks & Telemetry Charts)", () => {
  it("renders one independent <polyline> per segment and never bridges across redacted gaps", () => {
    const svg = renderTrackSvg(
      [
        [
          [45.0023, 5.0],
          [45.006, 5.0],
        ],
        [
          [45.01, 5.0],
          [45.0137, 5.0],
        ],
      ],
      {
        privacyZones: [{ lat: 45.008, lon: 5.0, radius_m: 220 }],
      },
    );

    const polylines = svg.match(/<polyline\b/g) ?? [];
    expect(polylines).toHaveLength(2);
    expect(svg).toContain('data-segment="0"');
    expect(svg).toContain('data-segment="1"');
    expect(svg).toContain("track-privacy-zone");
  });

  it("renders explicit No GPS track placeholder for indoor/empty tracks", () => {
    const svg = renderTrackSvg([]);
    expect(svg).toContain("No GPS track");
    expect(svg).not.toContain("<polyline");
  });

  it("renders separate telemetry chart polylines per segment without bridging cuts", () => {
    const telemetry: TelemetryBlobV1 = {
      schema: "telemetry.v1",
      sport: "cycling",
      start_time: 1764410423,
      segments: [
        [
          { t: 1764410423, lat: 45.0023, lon: 5.0, alt_m: 260, dist_m: 255, pwr_w: 210, hr_bpm: 145, cad_rpm: 88 },
          { t: 1764410460, lat: 45.006, lon: 5.0, alt_m: 280, dist_m: 666, pwr_w: 220, hr_bpm: 150, cad_rpm: 89 },
        ],
        [
          { t: 1764410500, lat: 45.01, lon: 5.0, alt_m: 300, dist_m: 1111, pwr_w: 215, hr_bpm: 148, cad_rpm: 87 },
          { t: 1764410537, lat: 45.0137, lon: 5.0, alt_m: 320, dist_m: 1522, pwr_w: 225, hr_bpm: 152, cad_rpm: 90 },
        ],
      ],
    };

    const coords = telemetrySegmentsToCoords(telemetry.segments);
    expect(coords).toHaveLength(2);

    const html = renderTelemetryChart(telemetry);
    expect(html).toContain("Elevation");
    expect(html).toContain("Power");
    expect(html).toContain("Heart Rate");
    // 3 channels x 2 segments = 6 independent polylines
    expect(html.match(/<polyline\b/g) ?? []).toHaveLength(6);
  });
});
