# Wire fixture provenance (read before trusting these bytes)

These fixtures were **authored from the broker playbook's documented wire facts, not
captured from live IG** (T2 had no live capture path). That boundary matters when weighing
them as evidence:

> **Cross-check 2026-09-27** against the prototype repo (Alex's permission): the scraped
> labs.ig.com reference (`docs/reference/ig-api-reference-summary.md`, now in this repo),
> the field-proven `backfill.py` (ran live for months), and trading-ig's source. Newly
> **corroborated**: prices candles keyed on ISO-format `snapshotTimeUTC` with
> `openPrice/highPrice/lowPrice/closePrice` as `{bid, ask}` objects (backfill.py parses
> exactly this); `metadata.allowance.remainingAllowance` + `.allowanceExpiry` (trading-ig
> reads these names); the full error-code catalogue incl.
> `error.public-api.failure.missing.credentials`; login/switch/accounts shapes; the
> dealingRules v3 structure. **Still authored** (validate at first live contact): the
> `max`/`pageSize` query-param spellings, `totalAllowance`, `lastTraded`,
> `lastTradedVolume`, and login-response fields we don't read.

- **Playbook-anchored** (independently documented in `docs/inherited/ig-broker-playbook.md`):
  `snapshotTimeUTC` as the timezone-proof key (§4.2) · the dealing-rules `{unit, value}`
  pairs, names, and demo values incl. the PERCENTAGE units (§5.1) · `currentAccountId` +
  `accounts[]` shape and the preferred-account scenario (§1.1/§1.4) · CST/X-SECURITY-TOKEN
  as response headers (§1.3) · the error codes (§1.6) · the 10,000/week allowance (§6).
- **Authored model** (the author's best reconstruction — NOT independently anchored):
  allowance field names (`remainingAllowance`/`totalAllowance`/`allowanceExpiry`), the
  `openPrice.{bid,ask,lastTraded}` structure, `lastTradedVolume`, the login response's
  non-essential fields, and the exact login/switch request body shapes.

**Real-wire validation:** the gated demo smoke (`demoSmoke`, T2 DoD) exercises the
`/session` path. **Run clean against live demo 2026-09-28 (Alex):** login v2 response
fields (`currentAccountId`, `accounts[]` with id/type/preferred, `lightstreamerEndpoint` —
the authored endpoint value matched the real one exactly) and CST/X-SECURITY-TOKEN
response headers all confirmed. Caveat: the profile's preferred account now equals the
configured account, so the **account-switch path was not exercised** on the wire (it
remains unit-tested only). `/markets` and `/prices` met the real wire on 2026-10-16 (E1-T6's
probe, `MarketHoursAndDatedPricesProbe`): **`captured-market-details-dax.json`** and
**`captured-prices-dated-window.json`** are real bytes, kept beside the authored fixtures with tests
parsing both. They showed `openingHours: null` for the DAX epic and that a dated request's `from`/`to`
are read in the account's local time. **Captured 2026-11-22** (E1-T17, B28; the probe `LoginAndApplicationProbe`, one login and one read):
**`captured-login-response-v2.json`** and **`captured-application.json`** keep IG's real structure, key order and
public values (the limits, the flags, the account types, the demo streaming host) with every personal value made
synthetic — the ids, the client id, the balances, the application names and keys — the same synthetic values the
authored fixtures use. They showed: the authored shapes were right, field for field; `timezoneOffset` is a whole
number of hours (`0` in UK winter time — the authored `1` is a summer value); ours is the second application, the
other `DISABLED`; and demo **publishes `allowanceAccountOverall` 30**, not the 10 the authored fixture took from
trading-ig. Whether demo *enforces* a lower rate than it publishes is unproven — the collector paces at 30 − 5 and
makes too few REST calls to have met a limit. Tests parse both the authored and the captured fixtures.
**Captured 2026-12-13** (E10-T1, B31; the probe `EmptyCandleProbe`, the whole of 2026-11-26 in one read):
**`captured-prices-empty-candle.json`** is five of the day's 1,301 candles (20:59–21:16Z, IG's own gaps between them), byte
for byte, with the response's metadata as served (its `size` is the whole day's). Market data only — nothing personal. It
showed IG's **empty candle**: 21:03Z with all eight bids and asks `null` and `lastTradedVolume` 8 — not the one-sided
candle the heal's refusal ("missing required field 'bid'") had suggested; no candle that day was one-sided. And IG charged
the empty candle: the week stood at 10,000 (the collector's last reading, Grafana) and IG answered 8,699 — 1,301 points
for 1,301 candles.

All credentials/tokens in fixtures and tests are obvious fakes; account ids and the
identifier reuse values the inherited playbook already publishes.

- `application-allowance.json` — **authored** from the documented `GET /operations/application`
  shape (two applications; ours second, so the key match is load-bearing). The demo
  `allowanceAccountOverall` of 10 is the trading-ig field evidence (demo enforces 10/min, not the
  published 30). Field names come from trading-ig's `rest.py` via
  `docs/reference/trading-ig-comparison.md` (our reference summary does not carry this endpoint's
  schema). The gated demo smoke (`IG_SMOKE=1 ./gradlew :ig-client:demoSmoke`) reads the endpoint for
  real and asserts both overall figures are positive — re-golden from its output when it next runs.
