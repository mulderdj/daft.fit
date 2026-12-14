// The rider's own Nostr relays and Blossom servers (Phase 9).
//
// No relay or server ships with the app: the rider adds their own. A relay is
// wss:// (ws:// only on the rider's own network: loopback, private Wi-Fi or
// Tailscale); a Blossom server is https:// (http:// on the same networks).
// URLs with a user name or password are refused, so no credential is ever
// stored in a URL. With onlyMyHosts on (the default), the app contacts only
// the hosts listed here, never a host named in someone else's event. With
// peerRelays on (the default), it may also read from, and gift-wrap to, the
// relays of riders the rider follows and of their circle members
// (peer-relays.js): public wss:// hosts only.

import { isPrivateIPv4 } from "./pairing-v2";

/** Public workout record (NIP-101e). */
export const WORKOUT_RECORD_KIND = 1301 as const;
/** Circle post: NIP-78 app data, encrypted content, `d` = CIRCLE_POST_D_PREFIX + circle + ":" + ride. */
export const CIRCLE_POST_KIND = 30078 as const;
export const CIRCLE_POST_D_PREFIX = "daft.fit:circle:" as const;

export const SHARE_MAX_RELAYS = 8;
export const SHARE_MAX_BLOSSOM = 4;
const MAX_URL_LENGTH = 512;

export interface ShareEndpoints {
  relays: string[];
  blossom: string[];
  onlyMyHosts: boolean;
  peerRelays: boolean;
}

export interface EndpointProblem {
  url: string;
  reason: "invalid" | "scheme" | "credentials" | "too-many";
}

export const emptyShareEndpoints = (): ShareEndpoints => ({ relays: [], blossom: [], onlyMyHosts: true, peerRelays: true });

/**
 * Well-known public servers the rider may choose to use: offered in Settings,
 * never set by default, so nothing is contacted until the rider saves them.
 * Everything sent to them is encrypted.
 */
export const SUGGESTED_ENDPOINTS: Readonly<{ relays: readonly string[]; blossom: readonly string[] }> = Object.freeze({
  relays: Object.freeze(["wss://relay.damus.io", "wss://nos.lol", "wss://relay.primal.net"]),
  blossom: Object.freeze(["https://blossom.primal.net", "https://cdn.satellite.earth"]),
});

/** The rider's own network: loopback, .local, private IPv4 or Tailscale. */
export function isOwnNetworkHost(hostname: string): boolean {
  const h = hostname.toLowerCase().replace(/^\[|\]$/g, "");
  if (h === "localhost" || h === "::1" || h.startsWith("127.")) return true;
  if (h.endsWith(".local") || h.endsWith(".ts.net")) return true;
  return isPrivateIPv4(h);
}

function checkUrl(raw: string, secure: string, plain: string): { url: string } | { reason: EndpointProblem["reason"] } {
  const text = raw.trim();
  if (!text || text.length > MAX_URL_LENGTH) return { reason: "invalid" };
  let u: URL;
  try { u = new URL(text); } catch { return { reason: "invalid" }; }
  if (u.username || u.password) return { reason: "credentials" };
  if (u.protocol !== secure && !(u.protocol === plain && isOwnNetworkHost(u.hostname))) return { reason: "scheme" };
  if (u.search || u.hash) return { reason: "invalid" };
  const path = u.pathname.replace(/\/+$/, "");
  return { url: `${u.protocol}//${u.host}${path}` };
}

/** What a refused entry is called on screen: never a user name, password or query from it. */
function shown(raw: string): string {
  try {
    const u = new URL(raw.trim());
    return `${u.protocol}//${u.host}${u.pathname.replace(/\/+$/, "")}`.slice(0, 80);
  } catch {
    return raw.trim().replace(/[^\s/@]*@/, "").slice(0, 40);
  }
}

function cleanList(values: unknown, secure: string, plain: string, max: number, problems: EndpointProblem[]): string[] {
  const out: string[] = [];
  const list = Array.isArray(values) ? values : [];
  for (const v of list) {
    const raw = String(v ?? "");
    if (!raw.trim()) continue;
    const r = checkUrl(raw, secure, plain);
    if ("reason" in r) { problems.push({ url: shown(raw), reason: r.reason }); continue; }
    if (out.includes(r.url)) continue;
    if (out.length >= max) { problems.push({ url: r.url, reason: "too-many" }); continue; }
    out.push(r.url);
  }
  return out;
}

/** Cleans what the rider typed or what storage holds; bad entries are left out and reported. */
export function normalizeShareEndpoints(value: unknown): { endpoints: ShareEndpoints; problems: EndpointProblem[] } {
  const v = (value && typeof value === "object" ? value : {}) as Record<string, unknown>;
  const problems: EndpointProblem[] = [];
  const relays = cleanList(v.relays, "wss:", "ws:", SHARE_MAX_RELAYS, problems);
  const blossom = cleanList(v.blossom, "https:", "http:", SHARE_MAX_BLOSSOM, problems);
  return { endpoints: { relays, blossom, onlyMyHosts: v.onlyMyHosts !== false, peerRelays: v.peerRelays !== false }, problems };
}

/** May the app open this URL? Always for a listed host; others only with onlyMyHosts off. */
export function canContact(url: string, endpoints: ShareEndpoints): boolean {
  let origin: string;
  let scheme: string;
  try {
    const u = new URL(url);
    if (u.username || u.password) return false;
    scheme = u.protocol;
    origin = `${u.protocol}//${u.host.toLowerCase()}`;
  } catch { return false; }
  if (!["wss:", "ws:", "https:", "http:"].includes(scheme)) return false;
  const mine = [...endpoints.relays, ...endpoints.blossom].some((e) => {
    try {
      const eu = new URL(e);
      return `${eu.protocol}//${eu.host.toLowerCase()}` === origin;
    } catch { return false; }
  });
  if (mine) return true;
  if (endpoints.onlyMyHosts) return false;
  const ws = scheme.startsWith("ws");
  return "url" in checkUrl(url, ws ? "wss:" : "https:", ws ? "ws:" : "http:");
}

/** For logs and status lines: scheme and host only, never a path or query. */
export function hostOf(url: string): string {
  try { const u = new URL(url); return `${u.protocol}//${u.host}`; } catch { return "(invalid url)"; }
}
