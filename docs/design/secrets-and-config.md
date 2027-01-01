# Secrets & Configuration — the platform approach (D16)

> How credentials and machine config are handled everywhere: local dev, every deployed
> service, CI, and the multi-user platform era. Designed once, 2026-09-28 (Alex's ask:
> "get this right the first time"). The playbook's scar tissue applies (§1.7 — two real
> leak incidents in one week): secrets live in tiny, single-purpose, radioactive files.

## The five principles

1. **Apps read plain environment variables. Only.** Never files, never stores, never SDK
   calls — the *injector* varies by context (script, direnv, compose, secret manager); the
   app's contract never does. Required variables fail at startup naming the exact key; no
   code defaults for anything machine- or account-shaped. *(2026-12-14, E10-T3: the streams
   are a file the collector reads — `TRADEBENCH_STREAMS_FILE` — but they are config, not secrets:
   the streams file holds no credential by rule, an unknown field refuses it, and credentials still
   arrive only as environment variables.)*
2. **One flag pins one environment, and the flag selects the credential set.**
   The environment, `demo|live`, selects `IG_DEMO_*` or `IG_LIVE_*` exclusively
   (`IgEnvironment.envPrefix()`). Flipping environments can never mix credentials with the
   wrong base URL, *by construction*. *(Since E10-T3 the flag is the stream's mandatory
   `environment` (D41), no longer `TRADEBENCH_IG_ENV`: a key's streams pin it, and the key's own
   env file must carry the matching set — a live stream given only `IG_DEMO_*` refuses to start.)*
3. **One key per account is IG's reality — isolation comes from discipline, not key
   issuance.** *(Corrected 2026-09-28, Alex + playbook §6: IG issues ONE key per account;
   an earlier draft claimed per-service keys from the scraped reference — the playbook's
   empirical record wins.)* All services **and** humans on an account share its single key,
   each holding their own session/connection (two concurrent LS connections on one demo key
   are field-proven to work; IG's FAQ still warns against multiplying them). The
   discipline that replaces key separation: the >60s login stagger between any two
   processes (built into the client), the single-instance guard (advisory
   lock, T4 — one a key since the launcher), a minimal connection count — and no ad-hoc tooling against an account while
   its service streams, or accept the shared-key risk knowingly. A key is named for its
   user and environment (`platform-demo`, `platform-live`), and its collector is the one process that streams with it.
4. **Service identity ≠ user data.** Env files carry *service* credentials only. In the
   multi-user era (E8 login), platform users' broker credentials are **data**: entered via
   the UI, stored in Postgres encrypted at the application layer (AES-GCM), with the master
   key arriving — like every other secret — through the service's env. Env files never
   grow per-user entries.
5. **Secrets exist in exactly one place per context** (matrix below), reach machines by
   hand (scp/console — rare, deliberate), and appear nowhere else: not the repo, not CI,
   not logs (`toString` masking is tested), not chat/PRs. GitGuardian is the backstop, not
   the plan.
6. **Everything in the env file is sensitive, not only the secrets** (ruled 2026-10-10,
   after two real account ids were found in test fixtures and redacted): URLs, hostnames,
   usernames, account ids, instance names — a value is in `.env` precisely because it is
   personal and of no relevance to anyone else (public market identifiers, the IG epics the
   repo uses as examples, are the exception). Tests, wire fixtures, docs and
   the board use synthetic values of the same shape; the pre-PR doctrine review greps the
   tree for every `.env` value and reports a leak by variable name, never by value (G1).

## The matrix — where secrets live, per context

| Context | Location | Loader | Notes |
|---|---|---|---|
| Local dev | `.env` at repo root (gitignored) | `scripts/run-capture.sh` (`set -a; source`), or direnv `.envrc` | `.env.example` documents names; single-quote values (`$` trap) |
| Deployed service (T7+) | `/etc/tradebench/<service>.env`, root-owned `0600`; a key's IG credentials in `/etc/tradebench/keys/<key>.env` (E10-T3; the folder `0700` and the files `0600`, owned by the image's user, mounted read-only) | compose `env_file:` for the service's file; the launcher reads each key's file itself and hands it to that key's child alone, never into the container's environment | the service's file holds no IG credential since E10-T3; the streams file `streams.yaml` is config (`0644`), not a secret |
| CI | **nothing** | — | no broker secrets in CI ever; integration-gated tests don't run there |
| Multi-user era | encrypted DB columns | app decrypts with env-provided master key | E8; never env files |
| Optional local upgrade | 1Password | `op run --env-file` injects at launch | same variable names; secrets never on disk |

## Variable naming (the stable contract)

- ~~`TRADEBENCH_IG_ENV`~~ — *retired 2026-12-14 (E10-T3)*: the environment, `demo` | `live`, is the stream's — a
  mandatory field of each stream (D41) — and selects everything IG-side; the collector refuses to start if the
  entry is still set.
- `IG_DEMO_IDENTIFIER / PASSWORD / API_KEY / ACCOUNT_ID` and the `IG_LIVE_*` mirror — only
  the selected set is read.
- `TRADEBENCH_INSTANCE` — every process names itself before acting.
- `TRADEBENCH_ARCHIVE_ENDPOINT / REGION / BUCKET / ACCESS_KEY_ID / SECRET_ACCESS_KEY` — the daily
  archive's S3-protocol bucket (E1-T6): all five or none; the access key and secret are secrets.
- ~~`TRADEBENCH_USER`~~ — *retired 2026-12-14 (E10-T3)*: the owner of the rows is the stream's `user` now (D31's
  `platform` the platform tier's); refused if still set.
- `TRADEBENCH_STREAMS_FILE`, `TRADEBENCH_KEY` — the streams' file and the key a collector process runs (E10-T3). The
  stream file holds no secret (an unknown field refuses it); a key's IG credentials are its own env file,
  `/etc/tradebench/keys/<key>.env`. On the box `TRADEBENCH_KEY` is never in an env file: the launcher sets it for each
  child, with the child's instance (`<instance>-<key>`) and its key's credentials; it is set by hand only for a
  collector run alone (`scripts/run-capture.sh`, from `.env`) or `bin/reload-ticks`.
- `TRADEBENCH_KEYS_DIR`, `TRADEBENCH_CHILD_COMMAND`, `TRADEBENCH_CHILD_HEAP` — the launcher's own (the keys' folder, the
  child's command, its heap), set in `deploy/compose.prod.yaml`; never handed to a child.
- `TRADEBENCH_PING_URL` — the dead-man ping's check (optional): the launcher's on the box, kept from its children; a
  collector run alone pings it itself.
- `TRADEBENCH_DB_MIGRATE_USER / PASSWORD` — the owner role Flyway runs as, both or neither (the service itself runs as
  the DML-only app role).
- ~~`TRADEBENCH_SINK`~~, ~~`TRADEBENCH_CAPTURE_DIR`~~ — *retired with the jsonl sink*: the collector always
  writes to the database; refused if still set.
- `TRADEBENCH_BACKUP_BUCKET`, `TRADEBENCH_BACKUP_PING_URL` and rclone's `RCLONE_CONFIG_R2_*` — the nightly dump's
  (`deploy/backup.sh`, in the box's `backup.env`), not the collector's: the backup bucket, its own token scoped to it.
- `TRADEBENCH_*` for all service config (`_DB_URL`, `_DB_PASSWORD`; later `_SMTP_*`,
  `_MASTER_KEY`).
- Source attribution follows the environment automatically (`ig-stream-demo` /
  `ig-stream-live`) — captured data always knows which wire it came from (PRD §7).

## Demo vs live is its own axis — never derived from the app's dev/staging/prod

**The IG environment is deliberately independent of any application environment.** Each
stream pins its IG side explicitly (until E10-T3, `TRADEBENCH_IG_ENV` in the instance's env file); app-staging↔IG-demo and
app-prod↔IG-live are the *typical* pairings, but they are convention, not code — a staging
instance may point at IG-live (e.g. shadow-diff verification) and a prod instance at
IG-demo (e.g. first cautious deploy), and nothing in the platform assumes otherwise.

**The capture path:** T3–T7 run against IG-demo (the demo account's key). Once deployed
and stable, prod capture moves to the **live account's key** (capture wants the account
that will trade — demo data quality differs, playbook §1.5). *(As built: production streams
the live key beside the demo key, each key its own collector process under the launcher and
its rows under its own environment's source.)* Since that key is the
account's only one, its reliability is observable cleanly in the service's events/digest
*provided* human ad-hoc use of the live key stays rare and outside market hours — a
runbook rule, not a mechanism, until IG offers better.

## Lifecycle

Rotation = edit the env file, restart the service (document per-key steps in the T7
runbook). A key's IG credentials: edit its `keys/<key>.env` and restart the container — a
running child keeps the credentials it was started with; only a parked key (one IG refused)
is started again as soon as its file changes. Suspected leak = revoke at IG **first**, rotate second. Adding a service = new
key at IG, new env file, new runbook line. Moving to a cloud secret store later (SSM etc.)
is mechanical: it becomes another injector behind the same variable names.
