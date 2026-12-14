// The rider's follows, kept private (NIP-51 style, kind 30000): who they
// follow, which hidden circle holds their mutual follows, and who told them
// they follow back. The whole list is encrypted to the rider themselves
// (NIP-44), so a relay sees one opaque replaceable event and never the follow
// graph. Paired devices and a fresh install read it back.
// See docs/superpowers/spec-following-feed.md.

import { finalizeEvent } from "nostr-tools/pure";
import { verifySignedEvent } from "./nostr";
import { openForSelf, sealForSelf } from "./circles";

export const FOLLOW_LIST_KIND = 30000 as const;
export const FOLLOW_LIST_D = "daft.fit:follows" as const;
const HEX64 = /^[0-9a-f]{64}$/;
const HEX32 = /^[0-9a-f]{32}$/;
/** At most this many follows, and followers kept. */
export const FOLLOWS_MAX = 1000;

export interface Follow { pubkey: string; label: string; addedAt: number }
/** Someone who told the rider they follow them (or no longer do); circle: their hidden mutual circle. */
export interface Follower { circle: string; at: number; on: boolean }
export interface FollowList {
  /** when the rider last changed it (ms): the newest list counts */
  at: number;
  /** the rider's hidden mutual circle, the same on every device */
  mutual: string | null;
  follows: Follow[];
  followers: Record<string, Follower>;
}

const posInt = (v: unknown): v is number => Number.isSafeInteger(v) && (v as number) > 0;

/** Checks a list field by field; bad entries are left out. */
export function readFollowListValue(value: unknown): FollowList | null {
  const v = (value && typeof value === "object" ? value : null) as Record<string, any> | null;
  if (!v || !posInt(v.at)) return null;
  const follows: Follow[] = [];
  for (const f of Array.isArray(v.follows) ? v.follows : []) {
    if (follows.length >= FOLLOWS_MAX) break;
    if (!f || typeof f.pubkey !== "string" || !HEX64.test(f.pubkey) || follows.some((x) => x.pubkey === f.pubkey)) continue;
    follows.push({ pubkey: f.pubkey, label: typeof f.label === "string" ? f.label.trim().slice(0, 40) : "", addedAt: posInt(f.addedAt) ? f.addedAt : v.at });
  }
  const followers: Record<string, Follower> = {};
  for (const [pk, f] of Object.entries(v.followers && typeof v.followers === "object" ? v.followers : {}).slice(0, FOLLOWS_MAX)) {
    const x = f as Record<string, unknown>;
    if (HEX64.test(pk) && typeof x?.circle === "string" && HEX32.test(x.circle) && posInt(x.at) && typeof x.on === "boolean") {
      followers[pk] = { circle: x.circle, at: x.at, on: x.on };
    }
  }
  const mutual = typeof v.mutual === "string" && HEX32.test(v.mutual) ? v.mutual : null;
  return { at: v.at, mutual, follows, followers };
}

/** The signed list event: only a `d` tag in the clear, the rest sealed to the rider. */
export function signFollowList(list: FollowList, secretKey: Uint8Array, nowS: number) {
  const clean = readFollowListValue(list);
  if (!clean) throw new Error("bad follow list");
  return finalizeEvent({ kind: FOLLOW_LIST_KIND, created_at: nowS, tags: [["d", FOLLOW_LIST_D]], content: sealForSelf(clean, secretKey) }, secretKey);
}

/** Opens the rider's own list; null for anyone else's, a forged one or junk. */
export function openFollowList(event: unknown, secretKey: Uint8Array, pubkey: string): FollowList | null {
  try {
    const v = verifySignedEvent(event);
    if (!v || v.kind !== FOLLOW_LIST_KIND || v.pubkey !== pubkey) return null;
    if (!v.tags.some((t) => t[0] === "d" && t[1] === FOLLOW_LIST_D)) return null;
    return readFollowListValue(openForSelf(v.content, secretKey));
  } catch {
    return null;
  }
}
