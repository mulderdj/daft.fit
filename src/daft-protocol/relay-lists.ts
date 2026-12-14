// Peers' relays (outbox model, NIP-65), and the rider link.
//
// A rider publishes the relays they write to as a relay list (kind 10002, one
// `r` tag each). Others read it to find that rider's posts, circle posts and
// live beacons, and to reach them with a gift wrap. A rider link and a circle
// invite carry relay hints, so a first contact works before any list is known.
// See docs/superpowers/spec-following-feed.md.

import { nip19 } from "nostr-tools";
import { verifySignedEvent } from "./nostr";
import { normalizeShareEndpoints, isOwnNetworkHost } from "./share-endpoints";

export const RELAY_LIST_KIND = 10002 as const;
/** At most this many relays per rider, theirs or ours. */
export const RELAYS_PER_RIDER = 4;

const HEX64 = /^[0-9a-f]{64}$/;

/** Someone else's relay may be opened: public, wss://, passes the endpoint rules. */
export function isPeerRelay(url: string): boolean {
  try {
    const u = new URL(url);
    return u.protocol === "wss:" && !isOwnNetworkHost(u.hostname);
  } catch { return false; }
}

/** Only public, secure relay addresses that pass the endpoint rules, deduplicated, at most `max`. */
export function cleanRelays(list: unknown, max = RELAYS_PER_RIDER): string[] {
  const raw = Array.isArray(list) ? list.filter((u): u is string => typeof u === "string" && isPeerRelay(u.trim())) : [];
  const { endpoints } = normalizeShareEndpoints({ relays: raw });
  return endpoints.relays.slice(0, max);
}

/** The rider's relay list, to sign and publish. */
export function relayListTemplate(relays: readonly string[], nowS: number) {
  return {
    kind: RELAY_LIST_KIND,
    created_at: nowS,
    tags: cleanRelays(relays).map((r) => ["r", r]),
    content: "",
  };
}

/** A relay list that checks out: whose, which relays, when. Null for anything else. */
export function readRelayList(event: unknown): { pubkey: string; relays: string[]; createdAt: number } | null {
  const v = verifySignedEvent(event);
  if (!v || v.kind !== RELAY_LIST_KIND) return null;
  // a relay marked read-only isn't where the rider writes
  const relays = cleanRelays(v.tags.filter((t) => t[0] === "r" && t[2] !== "read").map((t) => t[1]));
  return { pubkey: v.pubkey, relays, createdAt: v.created_at };
}

/** A link to follow a rider: daftfit://rider?p=<hex>&n=<name>&r=<relay>… */
export function riderLink({ pubkey, name = "", relays = [] }: { pubkey: string; name?: string; relays?: readonly string[] }): string {
  if (!HEX64.test(pubkey)) throw new Error("bad pubkey");
  const q = new URLSearchParams({ p: pubkey });
  const n = String(name).trim().slice(0, 40);
  if (n) q.set("n", n);
  for (const r of cleanRelays(relays)) q.append("r", r);
  return `daftfit://rider?${q.toString()}`;
}

/**
 * Who to follow, from a rider link, a 64-hex ID, an npub or an nprofile.
 * Null for anything else (never throws).
 */
export function parseRider(text: unknown): { pubkey: string; name: string; relays: string[] } | null {
  try {
    const s = String(text ?? "").trim().replace(/^nostr:/, "");
    if (HEX64.test(s.toLowerCase())) return { pubkey: s.toLowerCase(), name: "", relays: [] };
    if (s.startsWith("daftfit://rider?")) {
      const q = new URLSearchParams(s.slice("daftfit://rider?".length));
      const pubkey = (q.get("p") ?? "").toLowerCase();
      if (!HEX64.test(pubkey)) return null;
      return { pubkey, name: (q.get("n") ?? "").trim().slice(0, 40), relays: cleanRelays(q.getAll("r")) };
    }
    if (s.startsWith("npub1") || s.startsWith("nprofile1")) {
      const d = nip19.decode(s);
      if (d.type === "npub") return { pubkey: d.data, name: "", relays: [] };
      if (d.type === "nprofile") return { pubkey: d.data.pubkey, name: "", relays: cleanRelays(d.data.relays ?? []) };
    }
    return null;
  } catch {
    return null;
  }
}
