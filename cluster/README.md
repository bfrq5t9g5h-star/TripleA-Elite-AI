# Distributed training — island-model parallel ES

This directory is the training infrastructure: a fleet of independent self-play "islands" that each
run an isolated (1+1) evolution strategy, plus a coordinator that periodically publishes the best
policy per power and migrates it into laggard islands.

Nothing here is TripleA-specific beyond the trainer invocation — it is a general island-model ES
harness over `claudetrainer.ClaudeTrainer`.

---

## The model

```
              ┌──────────────────────────────────────────────┐
   island 01  │ perpetual loop: game → game → game → …        │  own data dir, own weights
   island 02  │ each game = a fresh JVM, -Dclaude.ai.dir=…    │  no file contention, ever
      …       │ applies inbox migrations between games        │
   island NN  └──────────────────────────────────────────────┘
                                 │  reads only
                                 ▼
                        ┌────────────────┐
                        │  coordinator   │  every 600 s:
                        └────────────────┘   1. champion per power = best fitness.ema
                                 │           2. publish champion → best/  (atomic rename)
                                 │           3. queue migration into islands lagging by > gap
                                 ▼
                            best/weights-<Power>.properties
```

Each island owns its files outright; the coordinator only *reads* them and occasionally overwrites a
laggard's weights via atomic rename. Because every game is a fresh JVM that loads weights at startup,
swapping a file between games is race-free. Migrations land in a per-island `.migrate/` inbox that
`island-loop.sh` drains between games.

That is the whole trick: N islands cooperate with zero locking and zero shared mutable state.

---

## Two training roots

| Root | Launcher | Scale |
| --- | --- | --- |
| `~/triplea-claude` on the head node | `run-fleet.sh` | 4–6 islands, 8 cores / 31 GB |
| `/cluster/triplea-claude` (NFS-shared) | `run-fleet-distributed.sh` | 2 islands × ~17 compute nodes |

Both are selected by `TRIPLEA_CLAUDE_ROOT`. Every script is root-agnostic, and the two roots run
**independent** coordinators, champion pools, and migration graphs — they do not exchange policies.

The head node (`acropolis`) is the NFS server for `/cluster`, so the compute nodes read the same
bundle and write their island data straight back to the shared path. One coordinator on acropolis
therefore sees every island uniformly.

> The distributed fleet spans two Unix users (`student` on acropolis, the fleet user on the nodes)
> over one filesystem. `island-loop.sh` and `coordinator.sh` both set `umask 000` so neither can
> create a file the other cannot rewrite.

---

## Operating it

```bash
# from the Mac — ship jar + trainer classes + map + scripts (rsync, only changed files)
bash cluster/deploy.sh /Applications/TripleA.app/Contents/Resources/app/bin/game-headed-*.jar
RROOT=/cluster/triplea-claude bash cluster/deploy.sh /path/to/game-headed-*.jar

# head-node fleet
ssh acropolis 'ISLANDS=4 MAX_ROUNDS=10 MAX_MIN=15 bash ~/triplea-claude/cluster/run-fleet.sh'

# distributed fleet (see the SSH note below)
ssh acropolis 'SSH_USER=cluster SSH_KEY=$HOME/.ssh/cluster_rsa ISLANDS_PER_NODE=2 \
  bash /cluster/triplea-claude/cluster/run-fleet-distributed.sh'

# progress
ssh acropolis 'python3 /cluster/triplea-claude/cluster/fitness-report.py'

# stop cleanly — drops a STOP file; islands exit between games, no game dies mid-flight
ssh acropolis 'bash ~/triplea-claude/cluster/stop-fleet.sh'
ssh acropolis 'bash /cluster/triplea-claude/cluster/stop-fleet-distributed.sh'
```

**SSH into the compute nodes.** The working combination is `cluster@<node_ip>` with
`~/.ssh/cluster_rsa` on acropolis. The `beowulf` / `beowulf_rsa` defaults still baked into
`run-fleet-distributed.sh` and `stop-fleet-distributed.sh` are dead — that key no longer exists
(tracked as [BACKLOG.md](../BACKLOG.md) item 7). Pass `SSH_USER` / `SSH_KEY` explicitly until that is
fixed.

The shared `STOP` file is the reliable stop mechanism, since every node reads it over NFS. The
per-node hard-kill pass in `stop-fleet-distributed.sh` is best-effort cleanup and will report
"could not reach" for any node it cannot SSH to — that is not a failure to stop.

---

## Scripts

| Script | Role |
| --- | --- |
| `deploy.sh` | Mac → cluster. Ships the patched jar, trainer classes, map, and these scripts. `RROOT` picks the root. |
| `run-fleet.sh` | Starts N islands + a coordinator on the local host. Refuses to start over a live fleet. |
| `run-fleet-distributed.sh` | Starts `ISLANDS_PER_NODE` islands on every reachable host in `/cluster/good_hosts`, plus one coordinator over the shared root. |
| `island-loop.sh` | One island: perpetual self-play, warm-start from `seed/`, drains the `.migrate/` inbox between games. |
| `coordinator.sh` | Champion selection + elitist migration. `COORD_PERIOD=600`, `COORD_MIN_GAMES=6`, `COORD_MIGRATE_GAP=0.03`. |
| `stop-fleet.sh` / `stop-fleet-distributed.sh` | Drop `STOP`, then best-effort hard-kill. |
| `node-kill.sh` | Node-local sledgehammer: kills loops then game JVMs over several passes. |
| `fitness-report.py` | **The M6 pass criterion** — mean `fitness.ema` per completed ES batch, split Allied/Axis, plus per-power deltas and learned-weight drift. |
| `aggregate-stats.py` / `build-dashboard.py` | Roll island `history.csv` files into `dashboard-cluster.html`. |
| `sync-mac.sh` | Cluster → Mac: refreshes the dashboard and pulls champion weights so local play uses the newest policy. |

---

## Reading the results

`fitness-report.py` is the one to trust. It reports **mean `fitness.ema` at each completed ES batch**,
which is the metric the milestone is judged on.

Two traps it exists to avoid:

- **Do not use a max over islands.** `max(ema)` rises on its own as more islands report their first
  batch, and says nothing about learning.
- **Do not read the newest batch.** It is always a handful of the fastest islands. The report anchors
  its verdict on the last batch with `n ≥ 30` and marks thin batches with `*`.

Champion migrations are visible in `coordinator.log` as `power=X champion=<island> ema=… published`
and `queue-migrate(policy)` lines; islands log `applied migration …` between games. Note that
**`coordinator.log` is never rotated** — filter by date before counting anything
([BACKLOG.md](../BACKLOG.md) item 3).

---

## Operational gotchas

- **`pgrep -f <pattern>` over SSH self-matches** — the SSH command line contains the pattern, so it
  always reports at least one hit. Count game JVMs with `pgrep -c -x java`, or use `island.log` mtime.
  This once produced a convincing but entirely false "the fleet is ignoring STOP" reading.
- **`claude-ai.log` is append-only across restarts**, so error counts include pre-fix errors from
  earlier runs. Compare against a known baseline, not zero.
- **Fewer islands can mean more games.** Games are wall-clock bound, not search bound, so fewer
  islands means more cores per game means more rounds completed. 4 islands beat 6 on an 8-core head
  node.
- **Old weight schemas must be archived, not inherited.** `ClaudeBrain.load()` defaults unknown
  `base.*` keys but still reads `games`, `fitness.ema`, and `batch.*` from the file — so a stale file
  from a different architecture pre-anneals sigma and seeds an incumbent EMA that no new candidate can
  beat. Move `islands/`, `best/` and `seed/` aside before a schema change.
