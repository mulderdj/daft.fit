import type {
  AppConfig,
  FollowRecord,
  IdentityRecord,
  StoredActivity,
} from "../adapters/types";
import type {
  ActivityService,
  DiagnosticsSnapshot,
  FitRedactionPreview,
} from "../app/activityService";
import type { PrivacyZone, TelemetryBlobV1 } from "../protocol/types";
import { icons } from "./icons";
import { renderTelemetryChart } from "./telemetryChart";
import { renderTrackSvg, telemetrySegmentsToCoords } from "./trackSvg";

type ActiveTab = "feed" | "import" | "settings";

export interface ActivityAppCallbacks {
  onBlossomUrlChanged?: (url: string) => void;
}

function escapeHtml(value: string): string {
  return value
    .replaceAll("&", "&amp;")
    .replaceAll("<", "&lt;")
    .replaceAll(">", "&gt;")
    .replaceAll('"', "&quot;")
    .replaceAll("'", "&#39;");
}

function shortPubkey(pubkey: string): string {
  return pubkey.length > 16
    ? `${pubkey.slice(0, 8)}...${pubkey.slice(-6)}`
    : pubkey;
}

function shortHash(hash: string): string {
  return hash.length > 20 ? `${hash.slice(0, 12)}...${hash.slice(-8)}` : hash;
}

function formatDistanceKm(meters: number): string {
  return `${(meters / 1000).toFixed(2)} km`;
}

function formatDuration(seconds: number): string {
  const s = Math.max(0, Math.round(seconds));
  const h = Math.floor(s / 3600);
  const m = Math.floor((s % 3600) / 60);
  const rem = s % 60;
  if (h > 0) {
    return `${h}h ${String(m).padStart(2, "0")}m`;
  }
  return `${m}m ${String(rem).padStart(2, "0")}s`;
}

function formatTimestamp(unixSeconds: number): string {
  return new Date(unixSeconds * 1000).toLocaleString(undefined, {
    year: "numeric",
    month: "short",
    day: "2-digit",
    hour: "2-digit",
    minute: "2-digit",
  });
}

function formatBytes(bytes: number): string {
  if (bytes < 1024) return `${bytes} B`;
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`;
  return `${(bytes / (1024 * 1024)).toFixed(2)} MB`;
}

function errorMessage(err: unknown): string {
  return err instanceof Error ? err.message : String(err);
}

interface PendingImportState {
  filename: string;
  bytes: Uint8Array;
  preview: FitRedactionPreview;
}

interface DetailViewState {
  activity: StoredActivity;
  loading: boolean;
  telemetry: TelemetryBlobV1 | null;
  error: string | null;
}

export class ActivityApp {
  private readonly root: HTMLElement;
  private readonly service: ActivityService;
  private readonly callbacks: ActivityAppCallbacks;

  private activeTab: ActiveTab = "feed";
  private identity: IdentityRecord | null = null;
  private config: AppConfig | null = null;
  private follows: FollowRecord[] = [];
  private activities: StoredActivity[] = [];
  private diagnostics: DiagnosticsSnapshot | null = null;

  private syncing = false;
  private bannerMessage: { kind: "info" | "error"; text: string } | null = null;

  private pendingImport: PendingImportState | null = null;
  private importStep: string | null = null;
  private importError: string | null = null;

  private detail: DetailViewState | null = null;

  private readonly onOnlineHandler = (): void => {
    void this.handleSync();
  };

  constructor(
    root: HTMLElement,
    service: ActivityService,
    callbacks: ActivityAppCallbacks = {},
  ) {
    this.root = root;
    this.service = service;
    this.callbacks = callbacks;
  }

  public async mount(): Promise<void> {
    this.identity = await this.service.ensureIdentity();
    this.config = await this.service.getConfig();
    this.callbacks.onBlossomUrlChanged?.(this.config.blossomUrl);

    window.addEventListener("online", this.onOnlineHandler);
    await this.refreshLocalState();
    this.render();

    // Explicit foreground sync on app open (non-blocking)
    void this.handleSync();
  }

  public destroy(): void {
    window.removeEventListener("online", this.onOnlineHandler);
  }

  private async refreshLocalState(): Promise<void> {
    const [config, follows, activities, diagnostics] = await Promise.all([
      this.service.getConfig(),
      this.service.listFollows(),
      this.service.listVisibleActivities(),
      this.service.getDiagnostics(),
    ]);
    this.config = config;
    this.follows = follows;
    this.activities = activities;
    this.diagnostics = diagnostics;
  }

  private setBanner(kind: "info" | "error", text: string): void {
    this.bannerMessage = { kind, text };
  }

  private resolveAuthorLabel(pubkey: string): string {
    if (this.identity && pubkey === this.identity.pubkey) {
      return `You (${shortPubkey(pubkey)})`;
    }
    const follow = this.follows.find((f) => f.pubkey === pubkey);
    if (follow && follow.alias.length > 0) {
      return `${follow.alias} (${shortPubkey(pubkey)})`;
    }
    return shortPubkey(pubkey);
  }

  private async handleSync(): Promise<void> {
    if (this.syncing) return;
    this.syncing = true;
    this.render();
    try {
      const result = await this.service.syncFeed();
      await this.refreshLocalState();
      this.setBanner(
        "info",
        `Sync complete: ${result.storedActivities} new, ${result.fetchedActivities} fetched, ${result.appliedDeletions} tombstones applied.`,
      );
    } catch (err) {
      await this.refreshLocalState();
      this.setBanner("error", `Sync failed: ${errorMessage(err)}`);
    } finally {
      this.syncing = false;
      this.render();
    }
  }

  private async handleRetryPublish(eventId: string): Promise<void> {
    try {
      this.setBanner("info", "Retrying publish...");
      this.render();
      await this.service.retryPublish(eventId);
      await this.refreshLocalState();
      this.setBanner("info", "Activity published successfully.");
    } catch (err) {
      await this.refreshLocalState();
      this.setBanner("error", `Retry failed: ${errorMessage(err)}`);
    }
    this.render();
  }

  private async handleOpenDetail(eventId: string): Promise<void> {
    const activity = this.activities.find((a) => a.eventId === eventId);
    if (!activity) return;

    this.detail = {
      activity,
      loading: true,
      telemetry: null,
      error: null,
    };
    this.render();

    try {
      const telemetry = await this.service.loadTelemetryBlob(eventId);
      if (this.detail && this.detail.activity.eventId === eventId) {
        this.detail = {
          activity,
          loading: false,
          telemetry,
          error: null,
        };
      }
      await this.refreshLocalState();
    } catch (err) {
      if (this.detail && this.detail.activity.eventId === eventId) {
        this.detail = {
          activity,
          loading: false,
          telemetry: null,
          error: errorMessage(err),
        };
      }
      await this.refreshLocalState();
    }
    this.render();
  }

  private async handleDeleteActivity(eventId: string): Promise<void> {
    try {
      await this.service.requestDelete(eventId);
      this.detail = null;
      await this.refreshLocalState();
      this.setBanner(
        "info",
        "Local tombstone saved and NIP-09 deletion request sent. Previously synced public copies may persist on remote relays.",
      );
    } catch (err) {
      this.setBanner("error", `Deletion request failed: ${errorMessage(err)}`);
    }
    this.render();
  }

  private async handleFileSelected(file: File): Promise<void> {
    this.importError = null;
    this.pendingImport = null;
    this.importStep = "Parsing FIT file and applying privacy redaction...";
    this.render();

    try {
      const bytes = new Uint8Array(await file.arrayBuffer());
      const preview = await this.service.previewFitRedaction(bytes);
      this.pendingImport = {
        filename: file.name,
        bytes,
        preview,
      };
      this.importStep = null;
    } catch (err) {
      this.importStep = null;
      this.importError = errorMessage(err);
    }
    this.render();
  }

  private async handlePublishPending(): Promise<void> {
    if (!this.pendingImport) return;
    const { bytes } = this.pendingImport;
    this.importError = null;
    this.importStep =
      "Parsing -> Redacting -> Uploading blob to Blossom -> Publishing Nostr event...";
    this.render();

    try {
      const result = await this.service.importAndPublishFit(bytes);
      this.pendingImport = null;
      this.importStep = null;
      await this.refreshLocalState();
      this.activeTab = "feed";
      this.setBanner(
        "info",
        `Published activity ${shortHash(result.event.id)} (blob SHA-256 ${shortHash(result.sha256)}).`,
      );
    } catch (err) {
      this.importStep = null;
      this.importError = errorMessage(err);
      await this.refreshLocalState();
    }
    this.render();
  }

  private async handleCopyText(text: string, label: string): Promise<void> {
    try {
      await navigator.clipboard.writeText(text);
      this.setBanner("info", `${label} copied to clipboard.`);
    } catch {
      this.setBanner("error", `Clipboard write failed for ${label}.`);
    }
    this.render();
  }

  private renderHeader(): string {
    return `
      <header class="topbar">
        <div class="brand">
          ${icons.activity(18)}
          <span class="brand-title">Activity Feed</span>
          <span class="brand-tag">M1 Local-First</span>
        </div>
        <nav class="tabs" aria-label="Main navigation">
          <button type="button" class="tab ${this.activeTab === "feed" && !this.detail ? "is-active" : ""}" data-tab="feed">Feed</button>
          <button type="button" class="tab ${this.activeTab === "import" && !this.detail ? "is-active" : ""}" data-tab="import">${icons.upload(14)} Import .FIT</button>
          <button type="button" class="tab ${this.activeTab === "settings" && !this.detail ? "is-active" : ""}" data-tab="settings">${icons.settings(14)} Settings</button>
        </nav>
      </header>
    `;
  }

  private renderBanner(): string {
    if (!this.bannerMessage) return "";
    return `
      <div class="banner banner--${this.bannerMessage.kind}" role="status">
        <span>${escapeHtml(this.bannerMessage.text)}</span>
        <button type="button" class="btn-link" data-action="dismiss-banner">Dismiss</button>
      </div>
    `;
  }

  private renderFeed(): string {
    const cards =
      this.activities.length === 0
        ? `<div class="empty-state">
             <p>No activities synced yet.</p>
             <p class="muted">Import a .fit file or add a followed pubkey in Settings, then click Sync.</p>
           </div>`
        : this.activities
            .map((item) => {
              const m = item.manifest;
              const cyc = m.extensions.cycling;
              const needsRetry =
                item.publishStatus === "failed_upload" ||
                item.publishStatus === "failed_publish";
              const statusBadge = needsRetry
                ? `<span class="badge badge--warn">${icons.alert(13)} ${escapeHtml(item.publishStatus)}</span>`
                : `<span class="badge badge--ok">${icons.shieldCheck(13)} Verified signature</span>`;

              const trackSvg = renderTrackSvg(m.preview.segments, {
                width: 340,
                height: 130,
                ariaLabel: `${m.sport} route preview`,
              });

              return `
                <article class="card activity-card" data-open-detail="${escapeHtml(item.eventId)}">
                  <div class="card-header">
                    <div>
                      <div class="author">${escapeHtml(this.resolveAuthorLabel(item.pubkey))}</div>
                      <div class="meta">${escapeHtml(m.sport)} &middot; ${escapeHtml(formatTimestamp(m.start_time))}</div>
                    </div>
                    <div class="badges">
                      ${statusBadge}
                      ${m.privacy.redacted ? `<span class="badge badge--neutral">Redacted</span>` : ""}
                    </div>
                  </div>
                  <div class="card-preview">${trackSvg}</div>
                  <dl class="metrics-grid">
                    <div><dt>Distance</dt><dd>${escapeHtml(formatDistanceKm(m.distance_m))}</dd></div>
                    <div><dt>Duration</dt><dd>${escapeHtml(formatDuration(m.duration_s))}</dd></div>
                    <div><dt>Elevation</dt><dd>${Math.round(m.elevation_gain_m)} m</dd></div>
                    <div><dt>Avg Power</dt><dd>${cyc?.avg_power_w != null ? `${cyc.avg_power_w} W` : "--"}</dd></div>
                    <div><dt>Avg HR</dt><dd>${cyc?.avg_hr_bpm != null ? `${cyc.avg_hr_bpm} bpm` : "--"}</dd></div>
                  </dl>
                  ${
                    needsRetry
                      ? `<div class="card-error">
                           <span class="muted">${escapeHtml(item.lastError ?? "Publish incomplete")}</span>
                           <button type="button" class="btn btn--secondary" data-retry-event="${escapeHtml(item.eventId)}">Retry publish</button>
                         </div>`
                      : ""
                  }
                </article>
              `;
            })
            .join("");

    return `
      <section class="panel">
        <div class="panel-header">
          <h1>Feed</h1>
          <button type="button" class="btn btn--primary" data-action="sync" ${this.syncing ? "disabled" : ""}>
            ${icons.sync(15)} ${this.syncing ? "Syncing..." : "Sync"}
          </button>
        </div>
        <div class="feed-list">${cards}</div>
      </section>
    `;
  }

  private renderDetail(): string {
    if (!this.detail) return "";
    const { activity, loading, telemetry, error } = this.detail;
    const m = activity.manifest;
    const cyc = m.extensions.cycling;
    const isOwner = this.identity?.pubkey === activity.pubkey;

    const fullCoords = telemetry
      ? telemetrySegmentsToCoords(telemetry.segments)
      : m.preview.segments;
    const trackSvg = renderTrackSvg(fullCoords, {
      width: 600,
      height: 240,
      strokeWidth: 2.5,
      ariaLabel: `${m.sport} full route`,
    });

    const blobStatus = loading
      ? `<span class="badge badge--neutral">Loading &amp; verifying SHA-256...</span>`
      : error
        ? `<span class="badge badge--warn">${icons.alert(13)} Blob verification error</span>`
        : `<span class="badge badge--ok">${icons.shieldCheck(13)} Verified SHA-256: ${escapeHtml(shortHash(m.blob.hash))}</span>`;

    return `
      <section class="panel">
        <div class="panel-header">
          <button type="button" class="btn btn--secondary" data-action="close-detail">
            ${icons.back(15)} Back to Feed
          </button>
          <div class="badges">
            <span class="badge badge--ok">${icons.shieldCheck(13)} Verified signature</span>
            ${blobStatus}
          </div>
        </div>

        <div class="card">
          <div class="card-header">
            <div>
              <h2>${escapeHtml(m.sport)} &mdash; ${escapeHtml(this.resolveAuthorLabel(activity.pubkey))}</h2>
              <div class="meta">${escapeHtml(formatTimestamp(m.start_time))} &middot; Event ${escapeHtml(shortHash(activity.eventId))}</div>
            </div>
          </div>

          <div class="detail-track">${trackSvg}</div>

          <dl class="metrics-grid">
            <div><dt>Distance</dt><dd>${escapeHtml(formatDistanceKm(m.distance_m))}</dd></div>
            <div><dt>Duration</dt><dd>${escapeHtml(formatDuration(m.duration_s))}</dd></div>
            <div><dt>Elevation</dt><dd>${Math.round(m.elevation_gain_m)} m</dd></div>
            <div><dt>Avg Power</dt><dd>${cyc?.avg_power_w != null ? `${cyc.avg_power_w} W` : "--"}</dd></div>
            <div><dt>Avg HR</dt><dd>${cyc?.avg_hr_bpm != null ? `${cyc.avg_hr_bpm} bpm` : "--"}</dd></div>
            <div><dt>Avg Cadence</dt><dd>${cyc?.avg_cadence_rpm != null ? `${cyc.avg_cadence_rpm} rpm` : "--"}</dd></div>
            <div><dt>Blob Size</dt><dd>${escapeHtml(formatBytes(m.blob.size_bytes))}</dd></div>
            <div><dt>Segments</dt><dd>${telemetry ? telemetry.segments.length : m.preview.segments.length}</dd></div>
          </dl>

          <div class="detail-telemetry">
            <h3>Telemetry</h3>
            ${
              loading
                ? `<p class="muted">Fetching gzipped telemetry blob from Blossom and verifying SHA-256 locally...</p>`
                : error
                  ? `<div class="alert-box">${escapeHtml(error)}</div>`
                  : telemetry
                    ? renderTelemetryChart(telemetry)
                    : ""
            }
          </div>

          ${
            isOwner
              ? `<div class="danger-zone">
                   <div>
                     <strong>Request deletion (NIP-09)</strong>
                     <p class="muted">Creates a verified local tombstone and broadcasts a kind 5 deletion request. Previously synced public copies on third-party relays or followers may persist.</p>
                   </div>
                   <button type="button" class="btn btn--danger" data-delete-event="${escapeHtml(activity.eventId)}">
                     ${icons.trash(14)} Request deletion
                   </button>
                 </div>`
              : ""
          }
        </div>
      </section>
    `;
  }

  private renderImport(): string {
    const zonesCount = this.config?.privacyZones.length ?? 0;

    let previewMarkup = "";
    if (this.pendingImport) {
      const { filename, preview } = this.pendingImport;
      const s = preview.sanitized;
      const trackSvg = renderTrackSvg(s.preview.segments, {
        width: 560,
        height: 220,
        privacyZones: this.config?.privacyZones ?? [],
        ariaLabel: "Pre-publish redacted route preview",
      });

      previewMarkup = `
        <div class="card import-preview">
          <div class="card-header">
            <div>
              <h2>Redaction Preview &mdash; ${escapeHtml(filename)}</h2>
              <div class="meta">
                ${escapeHtml(s.summary.sport)} &middot;
                ${s.telemetry.segments.length} surviving segment(s) &middot;
                ${s.redacted ? "Privacy zones trimmed" : "No points intersected configured zones"}
              </div>
            </div>
            <span class="badge ${s.redacted ? "badge--ok" : "badge--neutral"}">
              ${s.redacted ? "Redacted locally" : `${preview.privacyZonesCount} zone(s) checked`}
            </span>
          </div>

          <div class="detail-track">${trackSvg}</div>

          <dl class="metrics-grid">
            <div><dt>Distance</dt><dd>${escapeHtml(formatDistanceKm(s.summary.distance_m))}</dd></div>
            <div><dt>Duration</dt><dd>${escapeHtml(formatDuration(s.summary.duration_s))}</dd></div>
            <div><dt>Elevation</dt><dd>${Math.round(s.summary.elevation_gain_m)} m</dd></div>
            <div><dt>Start (trimmed)</dt><dd>${escapeHtml(formatTimestamp(s.summary.start_time))}</dd></div>
          </dl>

          <p class="notice">
            Public activity notice: publishing uploads sanitized telemetry to your configured Blossom server and broadcasts a signed public kind 1301 event to your relays. Public copies synced by third parties cannot be guaranteed erased later.
          </p>

          <div class="actions-row">
            <button type="button" class="btn btn--primary" data-action="publish-pending" ${this.importStep ? "disabled" : ""}>
              ${icons.upload(15)} Publish Public Activity
            </button>
            <button type="button" class="btn btn--secondary" data-action="cancel-pending" ${this.importStep ? "disabled" : ""}>
              Cancel
            </button>
          </div>
        </div>
      `;
    }

    return `
      <section class="panel">
        <div class="panel-header">
          <h1>Import .FIT Activity</h1>
          <span class="badge badge--neutral">Active privacy zones: ${zonesCount}</span>
        </div>

        <div class="dropzone" id="fit-dropzone">
          ${icons.upload(24)}
          <p><strong>Drop a .fit file here</strong> or choose from disk</p>
          <p class="muted">Files are parsed and redacted strictly in your browser before anything is uploaded.</p>
          <input type="file" id="fit-file-input" accept=".fit,.FIT" class="file-input" />
          <label for="fit-file-input" class="btn btn--secondary">Select .fit file</label>
        </div>

        ${this.importStep ? `<div class="progress-box">${escapeHtml(this.importStep)}</div>` : ""}
        ${this.importError ? `<div class="alert-box">${escapeHtml(this.importError)}</div>` : ""}
        ${previewMarkup}
      </section>
    `;
  }

  private renderSettings(): string {
    const pubkey = this.identity?.pubkey ?? "";
    const cfg = this.config;
    const diag = this.diagnostics;

    const followsList =
      this.follows.length === 0
        ? `<p class="muted">Not following any other pubkeys yet.</p>`
        : `<ul class="item-list">
            ${this.follows
              .map(
                (f) => `
                  <li>
                    <div>
                      <strong>${escapeHtml(f.alias || "Unnamed rider")}</strong>
                      <code class="mono-sm">${escapeHtml(f.pubkey)}</code>
                    </div>
                    <button type="button" class="btn btn--secondary" data-remove-follow="${escapeHtml(f.pubkey)}">Remove</button>
                  </li>
                `,
              )
              .join("")}
          </ul>`;

    const zones = cfg?.privacyZones ?? [];
    const zonesList =
      zones.length === 0
        ? `<p class="muted">No privacy zones configured. Add home/work circles before publishing outdoor rides.</p>`
        : `<ul class="item-list">
            ${zones
              .map(
                (z, idx) => `
                  <li>
                    <code class="mono-sm">${z.lat.toFixed(5)}, ${z.lon.toFixed(5)} (radius ${z.radius_m} m)</code>
                    <button type="button" class="btn btn--secondary" data-remove-zone="${idx}">Remove</button>
                  </li>
                `,
              )
              .join("")}
          </ul>`;

    return `
      <section class="panel settings-grid">
        <h1>Settings &amp; Diagnostics</h1>

        <div class="card">
          <h2>Identity</h2>
          <p class="muted">Your local secp256k1 public key (hex). Share this with friends so they can follow your feed.</p>
          <div class="inline-copy">
            <code class="mono-box">${escapeHtml(pubkey)}</code>
            <button type="button" class="btn btn--secondary" data-action="copy-pubkey">${icons.copy(14)} Copy</button>
          </div>
        </div>

        <div class="card">
          <h2>Followed Riders</h2>
          ${followsList}
          <form id="follow-form" class="form-row">
            <input type="text" name="pubkey" placeholder="64-char hex pubkey" required pattern="[0-9a-fA-F]{64}" />
            <input type="text" name="alias" placeholder="Alias (optional)" />
            <button type="submit" class="btn btn--primary">${icons.plus(14)} Follow</button>
          </form>
        </div>

        <div class="card">
          <h2>Privacy Zones</h2>
          <p class="muted">All GPS points inside these circles are stripped locally and split into separate track segments before upload.</p>
          ${zonesList}
          <form id="zone-form" class="form-row">
            <input type="number" step="any" name="lat" placeholder="Latitude (e.g. 45.00000)" required />
            <input type="number" step="any" name="lon" placeholder="Longitude (e.g. 5.00000)" required />
            <input type="number" step="1" min="10" name="radius_m" placeholder="Radius (m)" value="250" required />
            <button type="submit" class="btn btn--primary">${icons.plus(14)} Add Zone</button>
          </form>
        </div>

        <div class="card">
          <h2>Relays &amp; Blossom Endpoint</h2>
          <form id="endpoints-form" class="form-stack">
            <label>
              <span>Nostr Relay URLs (one WebSocket URL per line)</span>
              <textarea name="relays" rows="3" required>${escapeHtml((cfg?.relays ?? []).join("
"))}</textarea>
            </label>
            <label>
              <span>Blossom Base URL</span>
              <input type="url" name="blossomUrl" value="${escapeHtml(cfg?.blossomUrl ?? "")}" required />
            </label>
            <div class="actions-row">
              <button type="submit" class="btn btn--primary">Save Endpoints</button>
            </div>
          </form>
        </div>

        <div class="card">
          <div class="card-header">
            <h2>Sync &amp; Connection Diagnostics</h2>
            <button type="button" class="btn btn--secondary" data-action="copy-diagnostics">${icons.copy(14)} Copy report</button>
          </div>
          ${
            diag
              ? `<dl class="diag-grid">
                   <div><dt>Configured Relays</dt><dd>${escapeHtml(diag.relays.join(", ") || "None")}</dd></div>
                   <div><dt>Blossom URL</dt><dd>${escapeHtml(diag.blossomUrl)}</dd></div>
                   <div><dt>Last Sync</dt><dd>${diag.lastSyncAt ? escapeHtml(formatTimestamp(diag.lastSyncAt)) : "Never"}</dd></div>
                   <div><dt>Last Sync Error</dt><dd>${escapeHtml(diag.lastSyncError ?? "None")}</dd></div>
                   <div><dt>Last Blossom HTTP</dt><dd>${diag.lastBlossomStatus ?? "No requests yet"}</dd></div>
                   <div><dt>Failed Publish Queue</dt><dd>${diag.failedPublishCount}</dd></div>
                   <div><dt>Local Blob Cache</dt><dd>${escapeHtml(formatBytes(diag.blobCacheBytes))} (${diag.blobCacheCount} blobs)</dd></div>
                 </dl>`
              : `<p class="muted">Diagnostics unavailable.</p>`
          }
        </div>
      </section>
    `;
  }

  private render(): void {
    let body = "";
    if (this.detail) {
      body = this.renderDetail();
    } else if (this.activeTab === "feed") {
      body = this.renderFeed();
    } else if (this.activeTab === "import") {
      body = this.renderImport();
    } else {
      body = this.renderSettings();
    }

    this.root.innerHTML = `
      <div class="shell">
        ${this.renderHeader()}
        ${this.renderBanner()}
        <main class="main">${body}</main>
      </div>
    `;

    this.bindEvents();
  }

  private bindEvents(): void {
    // Tab switching
    this.root.querySelectorAll<HTMLButtonElement>("[data-tab]").forEach((btn) => {
      btn.addEventListener("click", () => {
        const nextTab = btn.dataset.tab as ActiveTab;
        this.detail = null;
        this.activeTab = nextTab;
        this.render();
      });
    });

    // Dismiss banner
    this.root
      .querySelector<HTMLButtonElement>('[data-action="dismiss-banner"]')
      ?.addEventListener("click", () => {
        this.bannerMessage = null;
        this.render();
      });

    // Manual sync
    this.root
      .querySelector<HTMLButtonElement>('[data-action="sync"]')
      ?.addEventListener("click", () => {
        void this.handleSync();
      });

    // Retry failed publish (stop propagation so card click does not trigger)
    this.root
      .querySelectorAll<HTMLButtonElement>("[data-retry-event]")
      .forEach((btn) => {
        btn.addEventListener("click", (ev) => {
          ev.stopPropagation();
          const eventId = btn.dataset.retryEvent;
          if (eventId) {
            void this.handleRetryPublish(eventId);
          }
        });
      });

    // Open activity detail
    this.root
      .querySelectorAll<HTMLElement>("[data-open-detail]")
      .forEach((card) => {
        card.addEventListener("click", () => {
          const eventId = card.dataset.openDetail;
          if (eventId) {
            void this.handleOpenDetail(eventId);
          }
        });
      });

    // Close detail
    this.root
      .querySelector<HTMLButtonElement>('[data-action="close-detail"]')
      ?.addEventListener("click", () => {
        this.detail = null;
        this.render();
      });

    // Request deletion
    this.root
      .querySelector<HTMLButtonElement>("[data-delete-event]")
      ?.addEventListener("click", (ev) => {
        const btn = ev.currentTarget as HTMLButtonElement;
        const eventId = btn.dataset.deleteEvent;
        if (eventId) {
          void this.handleDeleteActivity(eventId);
        }
      });

    // FIT file input & dropzone
    const fileInput =
      this.root.querySelector<HTMLInputElement>("#fit-file-input");
    fileInput?.addEventListener("change", () => {
      const file = fileInput.files?.[0];
      if (file) {
        void this.handleFileSelected(file);
      }
    });

    const dropzone = this.root.querySelector<HTMLElement>("#fit-dropzone");
    if (dropzone) {
      dropzone.addEventListener("dragover", (ev) => {
        ev.preventDefault();
        dropzone.classList.add("is-dragover");
      });
      dropzone.addEventListener("dragleave", () => {
        dropzone.classList.remove("is-dragover");
      });
      dropzone.addEventListener("drop", (ev) => {
        ev.preventDefault();
        dropzone.classList.remove("is-dragover");
        const file = ev.dataTransfer?.files?.[0];
        if (file) {
          void this.handleFileSelected(file);
        }
      });
    }

    // Publish or cancel pending FIT
    this.root
      .querySelector<HTMLButtonElement>('[data-action="publish-pending"]')
      ?.addEventListener("click", () => {
        void this.handlePublishPending();
      });
    this.root
      .querySelector<HTMLButtonElement>('[data-action="cancel-pending"]')
      ?.addEventListener("click", () => {
        this.pendingImport = null;
        this.importError = null;
        this.render();
      });

    // Copy own pubkey
    this.root
      .querySelector<HTMLButtonElement>('[data-action="copy-pubkey"]')
      ?.addEventListener("click", () => {
        if (this.identity) {
          void this.handleCopyText(this.identity.pubkey, "Public key");
        }
      });

    // Copy diagnostics report
    this.root
      .querySelector<HTMLButtonElement>('[data-action="copy-diagnostics"]')
      ?.addEventListener("click", () => {
        if (this.diagnostics) {
          void this.handleCopyText(
            JSON.stringify(this.diagnostics, null, 2),
            "Diagnostics report",
          );
        }
      });

    // Add follow
    this.root
      .querySelector<HTMLFormElement>("#follow-form")
      ?.addEventListener("submit", (ev) => {
        ev.preventDefault();
        const fd = new FormData(ev.currentTarget as HTMLFormElement);
        const pubkey = String(fd.get("pubkey") ?? "");
        const alias = String(fd.get("alias") ?? "");
        void (async () => {
          try {
            await this.service.addFollow(pubkey, alias);
            await this.refreshLocalState();
            this.setBanner("info", "Followed pubkey added.");
          } catch (err) {
            this.setBanner("error", errorMessage(err));
          }
          this.render();
        })();
      });

    // Remove follow
    this.root
      .querySelectorAll<HTMLButtonElement>("[data-remove-follow]")
      .forEach((btn) => {
        btn.addEventListener("click", () => {
          const pubkey = btn.dataset.removeFollow;
          if (!pubkey) return;
          void (async () => {
            await this.service.removeFollow(pubkey);
            await this.refreshLocalState();
            this.setBanner("info", "Follow removed.");
            this.render();
          })();
        });
      });

    // Add privacy zone
    this.root
      .querySelector<HTMLFormElement>("#zone-form")
      ?.addEventListener("submit", (ev) => {
        ev.preventDefault();
        const fd = new FormData(ev.currentTarget as HTMLFormElement);
        const lat = Number(fd.get("lat"));
        const lon = Number(fd.get("lon"));
        const radiusM = Number(fd.get("radius_m"));
        if (
          !Number.isFinite(lat) ||
          !Number.isFinite(lon) ||
          !Number.isFinite(radiusM) ||
          lat < -90 ||
          lat > 90 ||
          lon < -180 ||
          lon > 180 ||
          radiusM <= 0
        ) {
          this.setBanner("error", "Enter valid latitude, longitude, and positive radius.");
          this.render();
          return;
        }
        const nextZone: PrivacyZone = { lat, lon, radius_m: radiusM };
        void (async () => {
          const current = await this.service.getConfig();
          await this.service.saveConfig({
            privacyZones: [...current.privacyZones, nextZone],
          });
          await this.refreshLocalState();
          this.setBanner("info", "Privacy zone added.");
          this.render();
        })();
      });

    // Remove privacy zone
    this.root
      .querySelectorAll<HTMLButtonElement>("[data-remove-zone]")
      .forEach((btn) => {
        btn.addEventListener("click", () => {
          const idx = Number(btn.dataset.removeZone);
          if (!Number.isInteger(idx)) return;
          void (async () => {
            const current = await this.service.getConfig();
            const nextZones = current.privacyZones.filter((_, i) => i !== idx);
            await this.service.saveConfig({ privacyZones: nextZones });
            await this.refreshLocalState();
            this.setBanner("info", "Privacy zone removed.");
            this.render();
          })();
        });
      });

    // Save relay + Blossom endpoints
    this.root
      .querySelector<HTMLFormElement>("#endpoints-form")
      ?.addEventListener("submit", (ev) => {
        ev.preventDefault();
        const fd = new FormData(ev.currentTarget as HTMLFormElement);
        const relaysRaw = String(fd.get("relays") ?? "");
        const blossomUrl = String(fd.get("blossomUrl") ?? "").trim();
        const relays = relaysRaw
          .split(/?
/)
          .map((line) => line.trim())
          .filter((line) => line.length > 0);
        if (relays.length === 0 || blossomUrl.length === 0) {
          this.setBanner("error", "Provide at least one relay URL and a Blossom base URL.");
          this.render();
          return;
        }
        void (async () => {
          await this.service.saveConfig({ relays, blossomUrl });
          this.callbacks.onBlossomUrlChanged?.(blossomUrl);
          await this.refreshLocalState();
          this.setBanner("info", "Relay and Blossom endpoints saved.");
          this.render();
        })();
      });
  }
}
