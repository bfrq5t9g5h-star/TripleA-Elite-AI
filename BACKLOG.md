# TripleA Claude AI — backlog

Compiled 2026-07-29, after the first full M6 cluster run (~27,000 games / 38 islands overnight).
Combines items flagged before the run with everything found during it.

Status key: **[verified 2026-07-29]** = confirmed against current code/cluster this session.
**[carried]** = flagged in an earlier session, not re-verified — check before acting.

---

## P0 — Fix before the next training run

These either corrupt the training data or make its results uninterpretable.

### 1. Per-power credit assignment — fitness is side-level, not power-level
**[verified 2026-07-29]** Germans, Italians and Japanese show *identical* `fitness.ema` to four
decimals at every batch (0.1271 → 0.1524); several Allied groups likewise. `ClaudeScore.compute`
scores the whole side, so N powers evolve N independent weight vectors against one shared number.
Each power's ES cannot distinguish its own contribution from its coalition partners'.

Consequence: the +15% Axis / +4.5% Allied gains are **coalition** improvements. Per-power weight
vectors are not currently trustworthy as per-power policy. This is the single biggest limiter on
what the ES can learn, and it silently caps everything downstream.

Options to weigh: per-power positional delta (that power's own territory/TUV swing) as fitness;
difference rewards (side score with vs. without that power's contribution); or accept side-level
and collapse to one shared vector per side, which at least stops pretending the vectors are
independent.

### 2. `history.csv` rotation check is width-blind
**[verified 2026-07-29]** `ClaudeBrain.HISTORY_HEADER_PREFIX = "timestamp,power,gamesPlayed,"`
(ClaudeBrain.java:253) and rotation only fires when the first line does *not* start with it
(:273). The pre-posture schema header —
`timestamp,power,gamesPlayed,lastRound,firstScore,finalScore,fitness,ema,kept,winPct,minWinPct,reserveFrac`
(see `history-old-1784576184619.csv`) — **does** start with that prefix, so 20-column rows would be
appended to a 12-column file with no error. We dodged this because the cluster's old header carried
a `posture` column. Compare the full header, or the column count, not a prefix.

### 3. `coordinator.log` is never rotated
**[verified 2026-07-29]** 5.4 MB / 52,173 lines on the shared root, of which only 20,699 are from
today. This actively misled analysis during this run — a raw `grep -c queue-migrate` returned 25,726
and looked alarming until filtered by date. Rotate per run, or have `run-fleet*.sh` timestamp it.

### 4. `COORD_MIGRATE_GAP` is one absolute threshold across two very different scales
**[verified 2026-07-29]** Default 0.03 applied to Allied ema ~0.43 (7% relative) and Axis ~0.13
(23% relative). Migration is therefore far more conservative for the Axis. Make it relative, or
per-side.

---

## P1 — Infrastructure and ops hygiene

### 5. ~~No version control at all~~ — RESOLVED 2026-07-29
Repo initialized and pushed to `github.com/bfrq5t9g5h-star/TripleA-Elite-AI`. `pre-m5-backup-*` and
`islands-v*-archive-*` are now redundant and gitignored; they can be deleted once you are confident
the history covers them. Note the ~6,000 lines of AI shipped with **no prior history**, so the initial
commit is the baseline — the two bug fixes from the M6 run are folded into it rather than isolated.

### 6. `cluster/overnight-reporter.sh` exists only on acropolis
**[verified 2026-07-29]** Written directly to the shared root during this run; not in the local
repo, so `deploy.sh` will never ship it and it is lost if that root is wiped. Pull it back into
`cluster/`.

### 7. SSH defaults are dead in *both* distributed scripts
**[verified 2026-07-29]** `run-fleet-distributed.sh` **and `stop-fleet-distributed.sh`** both default
to `SSH_USER=beowulf` / `SSH_KEY=$HOME/.ssh/beowulf_rsa`; that key no longer exists on acropolis.
Working combination is **`cluster@<node_ip>` with `~/.ssh/cluster_rsa`**. `run-fleet-distributed.sh`'s
header comment also disagrees with its own code (says `triplea_fleet`). Make the working values the
defaults in both.

Observed consequence on the 2026-07-29 shutdown: the per-node hard-kill pass reported "could not reach"
for several nodes. Harmless — the shared `STOP` file over NFS is what actually stops islands, and all
of them logged clean exits — but it looks like a failure and will mask a real one.

### 7a. `GRACE=40` is far too short to drain a 15-minute game
**[verified 2026-07-29]** Both stop scripts drop `STOP`, `sleep 40`, then hard-kill. But `MAX_MIN=15`,
so a game started 30 seconds earlier gets killed ~14 minutes early and its fitness contribution is
lost — the in-flight ES candidate silently ends up evaluated over 5 games instead of 6.

On the 2026-07-29 shutdown all 34 distributed islands logged clean `STOP file present - island
exiting` lines, but **only because the per-node hard-kill could not authenticate** (item 7) and they
were left to drain naturally. The 4 head-node islands, where the local `pkill` works fine, were killed
mid-game and logged no exit line at all. The graceful path is currently working by accident.

Fix: poll for the JVMs to exit up to a timeout of `MAX_MIN + slack`, rather than sleeping a flat 40 s.

### 7b. `ClaudeTrainer` has no build step in the repo
**[verified 2026-07-29]** `build.sh` compiles the 25 AI sources only; `src/claudetrainer/ClaudeTrainer.java`
is compiled by hand into `trainer/classes/`, which `train.sh` and `deploy.sh` both consume. Those three
`.class` files are therefore **committed as binaries** because nothing in the repo can regenerate them.
The `.vscode` build task compiles *all* of `src/` into `trainer/classes` with the IDE's JDK — which would
produce class version 70 and silently break every training run. Add a `--trainer` mode to `build.sh` that
compiles just that one file with `--release 25`, then gitignore `trainer/classes/`.

### 8. `sync-mac.sh` hardcodes the distributed root
**[verified 2026-07-29]** `CROOT=/cluster/triplea-claude` while `deploy.sh` defaults to
`~/triplea-claude`. Fine for the distributed fleet, silently wrong for the head node. Take the root
as an argument.

### 9. Scheduled report delivery is unreliable
**[verified 2026-07-29]** The 07:00 `CronCreate` job never fired — session-only cron only fires when
the REPL is idle, and a session processing monitor events all night never is. The acropolis-side
`overnight-reporter.sh` snapshot is what actually delivered. Treat in-session cron as best-effort;
the cluster-side artifact is the real mechanism.

### 10. Two compute nodes unreachable
**[verified 2026-07-29]** 17 of 19 hosts in `/cluster/good_hosts` came up (34 of a possible 38
islands); `192.168.2.193` has no route. Worth a sweep before the next run — it is ~10% of capacity.

### 11. Archive directories accumulating
`islands-v1-archive-*`, `islands-v2-archive-*`, `best-v2-archive-*`, `seed-v2-archive-*`,
`pre-m5-backup-*` on both roots. Harmless now (115 G free) but unmanaged. Subsumed by item 5.

---

## P2 — AI capability gaps

### 12. `PurchasePlanner` excludes sea and transports
**[verified 2026-07-29]** Explicit in the class docs (PurchasePlanner.java:28) — sea placement needs
adjacent-water handling that was never built. Knock-on: `purchase.navyBias` was dropped from the M5
weight vector because it had no consumer, and the AI can build transports only by never losing the
ones it starts with. Directly limits the amphibious/naval play that M3 enabled.

### 13. Real purchase design still deferred
**[carried]** M4 shipped a deliberate placeholder (greedy cost-efficiency + budget shares); the plan
called for a dedicated design pass that has not happened. Candidates parked, not chosen: a coarse
multi-turn macro-search over the same search/eval machinery, or hand-authored per-power strategic
archetypes selected by the ES.

### 14. Search is shallow — no move ordering or PV
**[verified 2026-07-29]** `search/` contains only `AlphaBetaSearch`, `MoveApplier`, `SearchResult`;
`MoveOrdering.java` was planned and never built. Observed telemetry is `depth=2, nodes=15` — the αβ
search barely branches and never approaches the 15 s `claude.ai.combatMoveBudgetMs`. There is a lot
of unused compute budget here, and move ordering is the standard way to spend it.

### 15. Full-coalition counter-response is deliberately pessimistic
**[carried]** The min ply models the entire enemy coalition responding, which is why mature-turn
values read as large negatives. Established as *not* a scoring bug (it cancels in the argmax), but
it does over-model the threat. Softening it is a deeper design change with regression risk.

### 16. Canal sea zones reject
**[carried]** e.g. Turkish Straits — `LOAD_AND_SAIL` routes through canal zones are rejected by the
engine and dropped gracefully. Known v1 gap.

### 17. Games are wall-clock bound, not round bound
**[verified 2026-07-29]** Mean game length 9.3 rounds against a `MAX_ROUNDS=10` cap — games end on
the 15-minute `MAX_MIN` timer, and the profile shows the Claude AI's own moves are only ~1.7 s each
(the built-in Hard/Hard+ opponents and battle resolution dominate). Variable-length games add noise
to fitness. Either accept it, or cut opponent cost so games finish on the round cap.

---

## P3 — ML direction (explicitly post-M6)

### 18. Learned move-ordering policy
**[carried]** Recommended first ML step: it only accelerates αβ and cannot change correctness.
Blocked on item 14 (there is no ordering layer to learn into yet).

### 19. Learned evaluation function via self-play TD-Leaf(λ)
**[carried]** Replace the fixed linear combiner in `PositionEvaluator` with a learned model trained
on features-to-outcome pairs harvested from the cluster corpus. The M6 run just produced ~27,000
games of exactly that data. Explicitly *not* recommended for ML: the combat model (the analytic one
is near-exact under Low Luck), purchase (needs item 13 first), or full AlphaZero MCTS (blocked by
`GameData` clone cost — the reason this project chose αβ).

---

## Fixed during this run (no action needed)

- `AirCombatPlanner.planEscortedFleets` built a `MoveDescription` from a zero-step route when an
  escorted enemy fleet occupied the planes' own sea zone. Pass A had the guard at line 116; pass B
  never inherited it. Fixed and validated: 0 new errors across 368,542 air strikes.
- `run-fleet-distributed.sh` guarded its coordinator launch with `pgrep -f "coordinator.sh"`, which
  matches any root — a running head-node coordinator made it silently skip the shared root's, so 34
  islands would never have published a champion or migrated. Now matches the full path.
- `cluster/fitness-report.py` anchored its verdict on the newest batch (always ~5 samples from the
  fastest islands), understating the trend. Now anchors on the last batch with n ≥ 30.

## Operational gotchas worth remembering

- `pgrep -f <pattern>` over SSH **self-matches** — the SSH command line contains the pattern. Count
  game JVMs with `pgrep -c -x java` or `island.log` mtime. This produced a false "fleet ignoring
  STOP" reading during this run.
- `claude-ai.log` is append-only across restarts, so error counts include pre-fix errors.
- Fewer islands means more cores per game means more rounds — 4 islands on the 8-core head node, not 6.
