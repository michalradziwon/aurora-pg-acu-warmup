# aurora-pg-warmup

Characterizes Aurora Postgres Serverless v2 ACU scaling under direct JDBC load
(through the AWS Advanced JDBC Wrapper). Each run answers two questions:

1. **What's the minimum time to ramp the cluster from `acu-min` to `acu-max`?**
2. **What's the smallest number of sustained parallel sessions that holds the
   cluster at `acu-max`?**

It does this by spawning N parallel JDBC sessions running a user-supplied query
in a tight loop, watching the cluster's `ServerlessDatabaseCapacity` in
CloudWatch. Session count grows exponentially until ACU saturates, then halves
until ACU drops — locating the sustain floor.

Sibling project to `amq-hammer`. ~70% of the AWS plumbing, ACU prep, and
metrics machinery is lifted from there.

## Status

**v0.2.13** — `run` + `sweep` + `compare` plus the new `lazy-acu-adjustment`
+ `lazy-sweep` modes for pure ACU control-plane characterization (no JDBC
load). `run` emits `timeseries.csv` + `summary.json` + `report.html`; sweeps
drive a cartesian YAML matrix and emit a multi-run compare HTML; lazy modes
emit `lazy-acu-summary.json` + `lazy-acu-trajectory.csv` + `lazy-acu-report.html`
per run plus a `LazyAcuCompareReport` HTML across runs.

**220 unit tests + 21 integration tests** (1 opt-in Docker E2E skipped by
default), all green.

Recent additions in v0.2: full integration test suite (Testcontainers PG +
LocalStack CW + JDK HttpServer RDS mock), `--iam-region` / `--iam-host` flags,
`--restore-band-on-startup` crash-recovery, `--skip-jdbc-url-rewrite`,
HikariCP-backed session pool, aggressive Ctrl-C shutdown, and the v0.2.13
`lazy-acu-adjustment` + `lazy-sweep` modes. See
[`docs/changelog.md`](docs/changelog.md) for the full list.

## Quick start

```bash
mvn package
JAR=target/aurora-pg-warmup-0.1.0-SNAPSHOT-shaded.jar

java -jar $JAR run \
  --jdbc-url "jdbc:aws-wrapper:postgresql://my-cluster.cluster-XYZ.us-west-2.rds.amazonaws.com:5432/postgres" \
  --jdbc-user warmup_user --jdbc-pass <pwd> \
  --rds-cluster-id my-cluster --aws-region us-west-2 \
  --acu-min 0.5 --acu-max 16 \
  --sql-file samples/cpu-bound.sql
```

Full build + run reference: **[`docs/build-and-run.md`](docs/build-and-run.md)**.

## Documentation

- **[`docs/build-and-run.md`](docs/build-and-run.md)** — build the jar / Docker
  image, run `run`/`sweep`/`compare`, all CLI flags grouped by purpose, IAM
  example, crash recovery, IT instructions, exit codes
- **[`docs/architecture.md`](docs/architecture.md)** — module tree, the warmup
  state machine, AWS JDBC Wrapper integration, test-seam idiom, crash recovery
  (`.band` sidecar), IT strategy
- **[`docs/decisions.md`](docs/decisions.md)** — design decisions log (v0.1 +
  v0.2): why one Connection per worker, why JDBC API for txn wrap, IAM as
  first-class flag, sidecar location, IT layering, etc.
- **[`docs/progress.md`](docs/progress.md)** — phase-by-phase implementation log
- **[`docs/changelog.md`](docs/changelog.md)** — versioned release notes

## The warmup algorithm

```
PREP_PRE_COOLDOWN
  Pin Min=Max=acu-min, poll CW until convergence (±0.5 for 2 samples).
  Restore Min/Max to (acu-min, acu-max) for the test phases.

WARMUP_RAMP (exponential)
  currentSessions = --warmup-initial-sessions     (default 1)
  loop:
    SessionPool.setTargetSize(currentSessions)
    sleep --warmup-step-duration                  (default 30s, sub-poll CW every 5s)
    if PhaseTransitionDetector.atMax fires:
       record warmup_done_at, warmup_peak_sessions; break
    if currentSessions >= --warmup-max-sessions   (default 256):
       log WARN "ramp ceiling hit"; record warmup_capped=true; break
    currentSessions *= --warmup-multiplier        (default 2)

SEARCH_DOWN (halving)
  loop:
    currentSessions = floor(currentSessions / 2)
    SessionPool.setTargetSize(currentSessions)
    sleep --warmup-step-duration
    if ACU has dropped below acu-max - --drop-tolerance for --drop-samples consecutive samples:
       record min_sustain_sessions = lastTargetSize * 2; break
    if currentSessions == 0:
       record min_sustain_sessions=0; break

DROP_BUFFER → COOLDOWN
  Pin Min=Max=acu-min, restore the cluster's pre-run band on exit.
```

## `lazy-acu-adjustment` — pure ACU control-plane characterization

Times Aurora's natural pacing of ACU band changes, with no JDBC load. Useful
when you want to know "how long does it actually take to walk from min to
desired and back?" without the load-test confounders of `run`.

The mode runs a fixed five-phase state machine:

1. **LAZY_FLOOR** — pin band to `[range_min, range_min]`, wait for convergence.
2. **LAZY_WARMUP** — set band to `[warmed, range_max]`, wait for convergence.
   This is the headline number.
3. **LAZY_DROP** — set band to `[range_min, drop_max]` to force a fast
   scale-down, wait for convergence.
4. **LAZY_SETTLE** — relax band to `[range_min, range_max]`, observe for
   `--settle-duration` (no convergence gate).
5. **LAZY_RESTORE** — return the band to whatever the cluster had before
   the run started (always runs in `finally`, even on Ctrl-C).

```bash
java -jar $JAR lazy-acu-adjustment \
  --rds-cluster-id my-cluster \
  --aws-region us-west-2 \
  --acu-range-min 1 --acu-range-max 256 \
  --acu-warmed 128 --acu-drop-max 8 \
  --settle-duration 10m --phase-timeout 60m \
  --output-dir ./lazy-out --yes
```

Outputs in `--output-dir`:

- `lazy-acu-summary.json` — phase wall-clocks (`t_to_floor`, `t_to_warm`,
  `t_to_drop`, `t_to_settle`, `t_to_restore`) plus per-phase final ACU
- `lazy-acu-trajectory.csv` — per-poll trace (phase, timestamp, ACU)
- `lazy-acu-report.html` — self-contained per-run HTML report
- A summary table on stdout

Validation: `--acu-range-min < --acu-range-max`, `--acu-warmed` within
`[range_min, range_max]`, `--acu-drop-max` within `[range_min, warmed]`.
Bad combinations exit `2` (USAGE).

## `lazy-sweep` — cartesian sweep over lazy-acu-adjustment params

Runs `lazy-acu-adjustment` once per cell of a cartesian matrix and emits
a side-by-side `LazyAcuCompareReport` HTML across the runs.

```bash
java -jar $JAR lazy-sweep \
  --rds-cluster-id my-cluster \
  --aws-region us-west-2 \
  --sweep-config samples/lazy-sweep-example.yaml \
  --output-dir ./lazy-sweep-out \
  --report ./lazy-sweep-out/compare.html
```

Sweep YAML schema (see `samples/lazy-sweep-example.yaml`):

```yaml
base:
  acu-range-min: 1
  acu-range-max: 256
  acu-warmed: 128
  settle-duration: 10m
  phase-timeout: 60m
matrix:
  acu-drop-max: [1, 4, 8, 32]
cooldown-between-runs: 60s
```

Each cell writes its own `run-NN-<label>/` subdir containing the same
artifacts as a single `lazy-acu-adjustment` run. The `--report` HTML
overlays per-phase wall-clocks across all successful runs.

## `lazy-sweep-rebuild-report` — recover a compare report after a partial sweep

If a `lazy-sweep` crashes mid-run (token expiry, SIGKILL, etc.), the runs
that *did* finish keep their full per-run artifacts on disk
(`lazy-acu-summary.json` + `lazy-acu-trajectory.csv`). This subcommand
re-renders the comparison HTML from those survivors without re-running
anything and without making any AWS calls — point it at the same YAML
and the same `--output-dir` the original sweep used:

```bash
java -jar $JAR lazy-sweep-rebuild-report \
  --rds-cluster-id my-cluster \
  --sweep-config samples/lazy-sweep-example.yaml \
  --output-dir ./lazy-sweep-out \
  --report ./lazy-sweep-out/compare.html
```

The rebuilder replays the matrix expansion deterministically, looks for
each expected `run-NN-<label>/` subdir, and includes any whose two
required artifacts are present. Missing or incomplete runs are logged
as `SKIP` lines. Pass `--skip-invalid` if the original sweep used it
(directory numbering must match what the original run produced).

Sweep-level `started_at` / `finished_at` in the rebuilt report are
approximated from the file mtimes of the present run dirs, since live
sweeps capture wall-clock snapshots that aren't recoverable from
artifacts alone.

## Running in Docker

> **Full reference:** [`docs/docker.md`](docs/docker.md) — covers all four
> subcommands, AWS-creds-vs-profile guidance, IAM permissions, common
> pitfalls, and exit codes.

Build once with `make build` (or pull from ECR), then bind-mount `/results`
for artifacts and `/logs` for the rolling log file. The image's `ENTRYPOINT`
is the jar, so anything after the image name is forwarded to picocli.

`LOG_FILE` defaults to `/logs/aurora-pg-warmup.log` inside the image, so
mounting `-v $PWD/aurora-pg-warmup-logs:/logs` automatically captures the
full log stream on the host.

### Single run (`lazy-acu-adjustment`)

```bash
mkdir -p ./results ./aurora-pg-warmup-logs
docker run --rm \
  --network host \
  -e AWS_ACCESS_KEY_ID -e AWS_SECRET_ACCESS_KEY -e AWS_SESSION_TOKEN \
  -e HTTP_PROXY -e HTTPS_PROXY \
  -e AWS_REGION=us-west-2 \
  -v "$PWD/results:/results" \
  -v "$PWD/aurora-pg-warmup-logs:/logs" \
  <ECR_URL>/aurora-pg-warmup:latest \
  lazy-acu-adjustment \
    --rds-cluster-id my-cluster \
    --acu-range-min 1 --acu-range-max 256 \
    --acu-warmed 128 --acu-drop-max 8 \
    --settle-duration 10m --phase-timeout 60m \
    --output-dir /results --yes
```

The container streams INFO logs to stderr and writes the same lines to
`/logs/aurora-pg-warmup.log` on the host. Per-poll lines for the lazy mode
include the same DB-side context the load mode emits, plus `db_load` and
`active_transactions` from CloudWatch:

```
phase=LAZY_FLOOR polling acu=2.0 target=1.0 delta=1.0 consecutive=0/2 elapsed=12s \
  min_acu=1.00 max_acu=1.00 failover=0 db_conn=114 db_cpu_pct=42 \
  db_freeable_memory_mb=512 db_load=0.18 active_transactions=3.20
```

`min_acu` / `max_acu` are the band the cluster currently has configured —
read **fresh from RDS `DescribeDBClusters`** on every poll (Aurora's
configured band is *not* exposed as a CloudWatch metric, so this is the
authoritative AWS-side source). On a transient RDS error the values fall
back to the orchestrator's last-set intent. The other DB fields come
from CloudWatch (`DatabaseConnections`, `CPUUtilization`, `FreeableMemory`,
`DBLoad`, `ActiveTransactions`, all `Average` statistic) and render as
`?` if their datapoint is missing for that poll. `failover=0` is always
`0` in lazy mode (no JDBC sessions to fail over).

### Sweep (`lazy-sweep`)

```bash
mkdir -p ./lazy-sweep-out ./aurora-pg-warmup-logs
docker run --rm \
  --network host \
  -e AWS_ACCESS_KEY_ID -e AWS_SECRET_ACCESS_KEY -e AWS_SESSION_TOKEN \
  -e AWS_REGION=us-west-2 \
  -v "$PWD/samples/lazy-sweep-example.yaml:/cfg/sweep.yaml:ro" \
  -v "$PWD/lazy-sweep-out:/results" \
  -v "$PWD/aurora-pg-warmup-logs:/logs" \
  <ECR_URL>/aurora-pg-warmup:latest \
  lazy-sweep \
    --rds-cluster-id my-cluster \
    --sweep-config /cfg/sweep.yaml \
    --output-dir   /results \
    --report       /results/compare.html
```

If you'd rather use a local AWS profile, replace the three `-e AWS_*`
credential vars with `-v "$HOME/.aws:/root/.aws:ro" -e AWS_PROFILE=...`.

## Sample SQL

- `samples/cpu-bound.sql` — pure-CPU bcrypt-style hash work
- `samples/io-bound.sql` — index range scan over `pg_class`
- `samples/quick-sanity.sql` — `SELECT 1`, won't drive ACU up

## Sample sweep

`samples/sweep-warmup-strategies.yaml` — varies `warmup-initial-sessions × warmup-multiplier` (4 runs).

## Known constraints

- **CloudWatch ACU has 1-minute granularity.** Bump `--warmup-step-duration` to `60s`
  if you want the convergence detector to behave intuitively. The
  `PhaseTransitionDetector` dedups by CW timestamp so duplicates don't count.
- **AWS Wrapper plugins require Aurora.** The default `failover2` plugin throws on
  vanilla Postgres. Set `--wrapper-plugins=""` for local PG.
- **Read-only by default.** Each query call is wrapped in `BEGIN ISOLATION LEVEL READ COMMITTED READ ONLY ... ROLLBACK`. Opt out with `--unsafe-write` (logs WARN, recorded in `summary.json`).
