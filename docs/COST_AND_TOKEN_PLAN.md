# Token Budget, Pricing & Calibration Plan

## 1. Reconciled Scenario Estimates (Milestone 1 — WP1 through WP6)

Treat these numbers as planning scenarios, not fixed quotes. Agentic coding costs are dominated by prompt-cache reads and cache writes across tool-call loops (~26:1 to 29:1 input-to-output ratio across fresh per-WP sessions with ~88% cache hit rate).

| Scenario | Cache Reads | Cache Writes | Uncached Input | Output / Reasoning | Total Tokens |
|---|---|---|---|---|---|
| **Lean M1** (fresh session/WP, clean tests) | 12.7M | 1.45M | 0.30M | 0.55M | **15.0M** |
| **Heavy M1** (extra UI/relay debug loops) | 25.5M | 2.90M | 0.60M | 1.00M | **30.0M** |

### Reference Pay-As-You-Go API Cost Scenarios (Nov 2026 Rates)
| Model | Input / Cache Write / Cache Read / Output (per 1M) | Lean M1 (15M) | Heavy M1 (30M) |
|---|---|---|---|
| Gemini 3.8 Flash | $0.75 / $0.75 / $0.075 / $3.75 | ~$4.33 | ~$8.29 |
| GPT-6.1 Sol | $2.00 / $2.50 / $0.10 / $10.00 | ~$11.00 | ~$21.00 |
| Claude Sonnet 5.5 | $2.00 / $2.50 / $0.20 / $10.00 | ~$12.27 | ~$23.55 |
| Gemini 3.1 Pro (<200K ctx) | $2.00 / $2.00 / $0.20 / $12.00 | ~$12.64 | ~$24.10 |
| Claude Opus 5.5 | $4.00 / $5.00 / $0.20 / $20.00 | ~$21.99 | ~$42.00 |

### Subscription Alternative
- **Google Antigravity:** Free tier (weekly quota) or Google AI Pro ($19.99/mo).
- **Claude Code:** Claude Pro ($20/mo; €18 HT / €21.60 TTC in France).
- Running one fresh session per Work Package (`/clear` in Claude Code) and disabling idle MCP servers minimizes context overhead and keeps M1 comfortably inside a single monthly Pro subscription.

---

## 2. Empirical Calibration Table (Fill After WP1 and WP2)

Record actual usage after **WP1** and **WP2** (`/cost` in Claude Code or provider usage logs). Multiply `(WP1 + WP2) × 3.5` for a grounded forecast of total Milestone 1 spend (WP3–WP6 typically represent ~70% of total burn).

| WP | Model / Tool | Input | Cache Write | Cache Read | Output / Reasoning | Tool Calls | Wall-Clock | Actual Cost |
|---|---|---|---|---|---|---|---|---|
| WP1 | | | | | | | | |
| WP2 | | | | | | | | |
| WP3 | | | | | | | | |
| WP4 | | | | | | | | |
| WP5 | | | | | | | | |
| WP6 | | | | | | | | |
| **Total** | | | | | | | | |

---

## 3. Operational Cost Controls
1. **Fresh session per WP:** Commit on green tests, run `/clear` (or open a new Antigravity session) between WPs.
2. **Avoid 5-minute mid-WP pauses on API billing:** Cache TTL expiry triggers 1.25× cache-write charges on the next turn.
3. **Keep WP1–WP5 headless:** Catch schema, redaction, and Blossom header bugs in fast `vitest` loops before paying UI iteration costs in WP6.
4. **Never re-encode binary `.fit`:** Parse read-only into `NormalizedActivity` and emit deterministic gzipped `telemetry.v1`.
