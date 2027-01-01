# ig-client — the IG broker library

**What it is.** A deliberately *dumb* library that speaks IG (REST + Lightstreamer) behind
vendor-neutral seams and decides nothing. Resilience policy lives in the consumer
(market-data-service), not here — the client throws typed errors and lets the service rule.

## Responsibilities

- **Session** (`ig.session`): `IgSessionManager` — login → account switch → token re-read;
  validate-before-relogin; `LoginRateGate` staggers logins >60s (one API key per account, D16).
- **REST** (`ig.rest`): `IgRestClient` — markets/prices/allowance, keyed on `snapshotTimeUTC`,
  fail-loud (never guesses a timestamp); exact `BigDecimal` bid/ask; dated minute ranges for the
  heal (`minuteCandlesBetween`), a candle IG serves with no price reported beside the candles
  (`EmptyCandle`), never as a bar; plus the account's real
  request budget (`GET /operations/application` → `ApplicationAllowance`, our key only, refused if
  the figure is unusable); a sliding-window `RequestPacer` whose budget discovery sets after login.
- **Streaming** (`ig.stream`): `StreamTransport` seam with `LightstreamerTransport` the only
  vendor-aware class; `StreamParsers` pure and never-throwing; `IgStreamSession` splits
  `subscribePrice` / `subscribeChart1m` (and `unsubscribe`, for a market removed in place) —
  pairing is the *service's* policy, not the client's.
- **Errors** (`ig.error`): typed fatal-vs-retryable families (e.g. `failure.kyc.required`).

## Boundaries

- Role-named interfaces (`HttpTransport`, `StreamTransport`), vendor-named impls
  (`JdkHttpTransport`, `LightstreamerTransport`) — swapping a provider is one class.
- Depends on nothing of ours, not even `core` — pinned by the collector's `ArchitectureTest`.
- Injectable timeouts and `Sleeper`; wire fixtures carry a provenance ledger.

*Teaches the concepts: Field Manual [ch. 1 — Sockets & Lightstreamer](../../../field-manual/market-data-service/01-sockets-and-lightstreamer.md).*
