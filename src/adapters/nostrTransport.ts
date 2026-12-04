import { SimplePool } from "nostr-tools";
import {
  ACTIVITY_EVENT_KIND,
  DELETION_EVENT_KIND,
  type NostrEvent,
} from "../protocol/types";
import type { TransportAdapter } from "./types";

export class NostrTransportAdapter implements TransportAdapter {
  private readonly pool: SimplePool;
  private readonly knownRelays = new Set<string>();

  constructor(pool?: SimplePool) {
    this.pool = pool ?? new SimplePool();
  }

  private trackRelays(relays: string[]): void {
    for (const url of relays) {
      this.knownRelays.add(url);
    }
  }

  public async publish(relays: string[], event: NostrEvent): Promise<void> {
    if (relays.length === 0) {
      throw new Error("Cannot publish Nostr event: no relays configured");
    }
    this.trackRelays(relays);
    await Promise.any(this.pool.publish(relays, event));
  }

  public async queryActivities(
    relays: string[],
    authors: string[],
    since?: number,
  ): Promise<NostrEvent[]> {
    if (relays.length === 0 || authors.length === 0) {
      return [];
    }
    this.trackRelays(relays);
    const filter =
      since !== undefined
        ? { kinds: [ACTIVITY_EVENT_KIND], authors, since }
        : { kinds: [ACTIVITY_EVENT_KIND], authors };
    const events = await this.pool.querySync(relays, filter);
    return events as NostrEvent[];
  }

  public async queryDeletions(
    relays: string[],
    authors: string[],
    since?: number,
  ): Promise<NostrEvent[]> {
    if (relays.length === 0 || authors.length === 0) {
      return [];
    }
    this.trackRelays(relays);
    const filter =
      since !== undefined
        ? { kinds: [DELETION_EVENT_KIND], authors, since }
        : { kinds: [DELETION_EVENT_KIND], authors };
    const events = await this.pool.querySync(relays, filter);
    return events as NostrEvent[];
  }

  public close(relays?: string[]): void {
    const targets = relays ?? Array.from(this.knownRelays);
    if (targets.length > 0) {
      this.pool.close(targets);
    }
    if (relays === undefined) {
      this.knownRelays.clear();
    } else {
      for (const url of relays) {
        this.knownRelays.delete(url);
      }
    }
  }
}
