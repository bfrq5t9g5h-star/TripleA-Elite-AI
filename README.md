# TripleA Elite AI

A from-scratch AI player for [TripleA](https://triplea-game.org/) (World War II Global 1940, 2nd
Edition), built on the **dlsAI** methodology: a selective move generator feeding an alpha-beta
negamax search over a lightweight board abstraction, with the search's play-shaping weights tuned by
a distributed evolution strategy running self-play games across a compute cluster.

It is not a wrapper around TripleA's built-in Hard AI. It replaces the decision pipeline entirely.

```
  live GameData ──► BoardSnapshot ──► SearchState (int counts, mutable)
                                          │
                    TacticMoveGenerator ──┤  bounded candidate tactics per territory
                                          │
                       AlphaBetaSearch ───┤  iterative-deepening negamax, make/unmake
                                          │
                     PositionEvaluator ───┘  leaf eval, coefficients from EvalWeights
                                          │
                   RootMoveMaterializer ──► real Unit/Route/MoveDescription to the engine
```

---

## Why it is built this way

TripleA's `GameData` is expensive to clone, which rules out the clone-per-node search that an
MCTS/AlphaZero approach needs. Instead the AI captures the board **once per decision** into a
`SearchState` of plain `int[][][]` unit counts and `int[]` ownership, then searches by mutating that
array in place via make/unmake deltas. Real `Unit` and `Territory` objects are never touched below
the root of a search. Only `RootMoveMaterializer` and the air planners translate the chosen move back
into engine calls.

Combat inside the search is resolved analytically (`DeterministicCombatModel`) — expected damage
`power / 6` per round with fractional casualties, rather than dice. Under Low Luck (which the trainer
enables) this is close to exact. Nothing computed there is ever reported to the engine as a result;
the engine's own `BattleDelegate` always rolls the real battle.

---

## Layout

| Path | What it is |
| --- | --- |
| [src/games/strategy/triplea/ai/fast/](src/games/strategy/triplea/ai/fast/) | The AI itself — see [its README](src/games/strategy/triplea/ai/fast/README.md) for the per-class architecture |
| [src/claudetrainer/ClaudeTrainer.java](src/claudetrainer/ClaudeTrainer.java) | Headless self-play game runner used by every training loop |
| [src/games/strategy/triplea/ai/pro/](src/games/strategy/triplea/ai/pro/) | Decompiled engine classes, kept as reference only — not compiled |
| [cluster/](cluster/) | Island-model distributed training — see [cluster/README.md](cluster/README.md) |
| [trainer/](trainer/) | Local (single-Mac) training loop, launchd job, logback config |
| [build.sh](build.sh) | Compile + patch the classes into the installed `TripleA.app` |
| [BACKLOG.md](BACKLOG.md) | Prioritized known issues and gaps, P0–P3 |

**Which sources actually compile.** `build.sh` compiles an explicit list of 25 files — the ones this
project authors. The rest of `src/` is decompiled engine code retained for reference; it still carries
decompiler artifacts (lombok imports, bad casts) and will not compile, but the correct compiled forms
already live inside the game jar, so `javac` resolves them from the classpath. Add a file to the
`SOURCES` array in `build.sh` only when you start editing it.

---

## Building

Requires **JDK 25** — TripleA's bundled JRE is Java 25, and class file major version must be exactly
69 or the game refuses to load the classes.

```bash
brew install openjdk@25
JAVA_HOME=/opt/homebrew/opt/openjdk@25 ./build.sh          # compile + verify class version
JAVA_HOME=/opt/homebrew/opt/openjdk@25 ./build.sh --patch  # ...then patch into TripleA.app (backs up the jar first)
```

A good build reports `25 source file(s)` and `class file major version: 69`. The `--patch` step writes
the classes into `/Applications/TripleA.app/Contents/Resources/app/bin/game-headed-*.jar`, keeping a
timestamped `.bak-*` beside it. Restart TripleA to pick it up; the player appears as
**"Claude Learning (AI)"** in the player-type dropdown.

There is no vendored copy of the TripleA engine — the installed app *is* the dependency.

---

## Training

Two loops, same trainer.

**Local**, one game at a time on the Mac:

```bash
GAMES=40 MAX_ROUNDS=12 bash trainer/train.sh
```

**Cluster**, tens of islands in parallel across the compute fleet — this is where the real training
happens. See [cluster/README.md](cluster/README.md).

Both run `claudetrainer.ClaudeTrainer`, which puts the Claude AI on a random side against a random
mix of the engine's Hard/Hard+ AIs, caps the game by round and wall clock, and fires each AI's
`finishGame` so learning persists.

---

## How learning works

Each power runs an independent **(1+1) evolution strategy** in `ClaudeBrain` over a 10-key play-shaping
weight vector (`schema=m5`):

| key | default | effect |
| --- | --- | --- |
| `eval.materialWeight` | 1.0 | multiplier on summed unit TUV at the search leaf |
| `eval.productionWeight` | 1.0 | multiplier on owned-territory production |
| `eval.victoryCityWeight` | 3.0 | multiplier on owned victory cities |
| `eval.placementCapacity` | 2.0 | flat bonus per territory holding a factory |
| `eval.frontPressure` | 0.3 | flat bonus per own unit adjacent to enemy territory |
| `purchase.reserve.early` | 0.0 | PU fraction held back, early game |
| `purchase.reserve.mid` | 0.0 | PU fraction held back, mid game |
| `purchase.reserve.late` | 0.0 | PU fraction held back, late game |
| `purchase.offenseBias` | 1.0 | tilts the land budget toward attack-strong (>1) vs defense-strong (<1) |
| `search.aggressionBias` | 0.0 | added to the value of any acting move — positive accepts marginal trades |

A candidate is evaluated over `BATCH_SIZE=6` games and kept if its mean fitness beats the incumbent
EMA. Mutation sigma anneals over the first `SIGMA_DECAY_GAMES=80` games.

**Fitness is deliberately not learnable.** `ClaudeScore.compute` is a fixed blend —
`0.55 · TUV share + 0.30 · production share + 0.15 · victory-city share` — so the ES cannot raise its
score by reshaping the yardstick it is measured against. The weights above only change *how the AI
plays* toward that fixed objective.

---

## Current state

Milestones M1–M5 (land tactics, negamax search, purchase/place, transports, air units, and the M5
rewire from a 23-knob vector to the 10-key learned vector) are complete. **M6 — cluster validation at
scale — passed** on the 2026-07-28/29 run: ~27,000 self-play games across 38 islands on 17 compute
nodes plus the head node, with one crash fixed mid-run and zero errors after it.

Mean `fitness.ema` by completed ES batch, both training roots:

```
  ALLIED   0.4155 (batch 1, n=305)  ->  0.4320 (batch 12, n=53)   +0.0165  (+4.0%)
  AXIS     0.1271 (batch 1, n=114)  ->  0.1434 (batch  9, n=33)   +0.0162  (+12.8%)
```

The single largest learned drift was `search.aggressionBias`, which the ES moved from `-0.005` to
`+0.395` — the AI taught itself to take marginal attacks it would otherwise decline.

**Important caveat.** `ClaudeScore` scores a whole *side*, so the N powers on a coalition all evolve
against one shared number and cannot distinguish their own contribution from their partners'. Germans,
Italians and Japanese show identical `fitness.ema` to four decimals at every batch. The gains above are
real but they are **coalition** gains; the per-power weight vectors are not yet trustworthy as
per-power policy. This is [BACKLOG.md](BACKLOG.md) item 1 and the biggest single limiter on what the ES
can currently learn.

Known gaps in play: the purchase planner excludes sea units and transports, the search has no move
ordering (observed `depth=2, nodes=15`, nowhere near its 15 s budget), and canal sea zones are
rejected. All tracked in [BACKLOG.md](BACKLOG.md).

---

## A note on paths

`cluster/deploy.sh` reads from `$HOME/triplea-claude-ai`, which is a symlink to this directory
(`~/VS Code/triplea-claude-ai`). Keep the symlink or the deploy scripts will not find the tree.
