# The AI — architecture

`FastAi` extends TripleA's `AbstractAi` directly, bypassing the built-in `AbstractProAi` heuristic
pipeline entirely. What follows is the path a single decision takes and the class that owns each step.

---

## One decision, end to end

```
 1. capture      GameData ──► BoardSnapshot ──► TerritoryGraph (static)  +  SearchState (per-turn)
 2. classify     FrontClassifier ──► TerritoryRole per territory (FRONT_LAND, REINFORCEMENT, SUPPLY…)
 3. generate     TacticMoveGenerator ──► bounded candidate Tactics per relevant territory
 4. search       AlphaBetaSearch ──► iterative-deepening negamax, make/unmake via MoveApplier
 5. evaluate     PositionEvaluator at each leaf, coefficients from EvalWeights
 6. materialize  RootMoveMaterializer ──► real Unit / Route / MoveDescription through IMoveDelegate
```

Steps 1–5 never touch a real `Unit` or `Territory`. Step 6 is the only place engine objects are
written, plus the two air planners, which run on engine objects by design.

---

## The board abstraction

| Class | Role |
| --- | --- |
| `board/TerritoryGraph` | Static per-game topology: adjacency, production and victory-city values, player/unit-type index tables. Built once per `GameData` and cached by identity — none of it changes during a game. |
| `board/SearchState` | Mutable per-decision board: `int[] owner`, `int[][][] unitCount`. Rebuilt fresh at the start of each move/purchase call, then mutated in place by the search. |
| `board/BoardSnapshot` | Facade pairing the static graph with the fresh per-turn state. |

This is the load-bearing design choice. `GameData` is too expensive to clone per node, so the search
operates on dense int indices and recurses by mutating one array. `MoveApplier` returns an `Undo`
that snapshot-restores the touched territories, which means the combat model's fractional results
never have to be arithmetically invertible.

## Classification

`classify/FrontClassifier` recomputes territory roles from the live board **every turn** — the paper's
hardcoded per-map classification does not survive a full-map game where fronts move as the war
progresses. A territory can hold several roles at once (`TerritoryRole` is a set), e.g. a coastal
factory territory is both `REINFORCEMENT` and `FRONT_LAND`.

## Move generation

`tactics/TacticMoveGenerator` produces the bounded candidate set that makes the search tractable —
this is the move-generation reduction the method depends on. Two entry points matching the engine's
two move phases, run as independent decisions since the board changes between them:

- **combat move** — `ATTACK` / `SPLIT_ATTACK` / `AMPHIBIOUS` / `PASS` for front territories
- **noncombat move** — `RETREAT` / `PASS` for front territories, `REINFORCE_ONE` / `REINFORCE_HOLD`
  for reinforcement and supply territories, and `LOAD_AND_SAIL`

`LOAD_AND_SAIL` is what makes `AMPHIBIOUS` possible: it loads coastal troops onto adjacent transports
and sails them next to an enemy coast, so next turn's combat-move generator has staged troops to
assault with.

## Search

`search/AlphaBetaSearch` is iterative-deepening negamax with alpha-beta pruning. A ply is one
player-turn of tactics; plies alternate between the viewer (maximizer) and **the entire enemy
coalition modelled as one minimizer**. Depth is a first-class knob (`-Dclaude.ai.searchDepth=N`), and
the previous iteration's best move is searched first to sharpen pruning.

Two things worth knowing:

- **The coalition minimizer is deliberately pessimistic.** Modelling every enemy power as responding
  in concert over-states the threat, which is why mature-turn values read as large negatives. It is
  not a scoring bug — it cancels in the argmax — but it does make the AI more cautious than the true
  position warrants.
- **The search is currently shallow.** Observed telemetry is `depth=2, nodes=15`, nowhere near the
  15 s `claude.ai.combatMoveBudgetMs`. There is no move ordering layer — `MoveOrdering.java` was
  planned and never built, and it is the standard way to spend that unused budget
  ([BACKLOG.md](../../../../../../../BACKLOG.md) item 14).

## Evaluation

`eval/PositionEvaluator` scores a leaf as a signed two-sided sum: every player is tagged `+1` (viewer
or ally), `-1` (at war), or `0` (neutral), and the score is signed unit TUV plus owned-territory value
plus two positional terms (factory holdings, forward-unit pressure). This mirrors the "us minus
everyone else" framing of the end-of-game fitness.

**Baseline rebasing** matters here. The raw signed sum is dominated by the static side imbalance — on
the global map the Allied coalition simply owns far more than the three Axis powers, so an Axis
viewer's raw value is a large negative even in a balanced game. That offset is identical at every leaf
of one search, so it cancels in the argmax and never changes the chosen move — but it made logged
values uninterpretable and left the alpha-beta window off-center. `rebaseTo` records the root's raw
value and subtracts it, so the search reports the viewer's **net swing this turn**.

`eval/EvalWeights` is the immutable per-turn snapshot of the learned coefficients, already
`base + delta` and clamped, threaded read-only into the evaluator, the negamax accept threshold, and
the purchase planner.

## Combat model

`combat/DeterministicCombatModel` resolves battles analytically: each round applies expected damage
(`power / 6`) rather than dice, with casualties removed cheapest-first as fractional counts, plus a
first-strike pre-pass. Under Low Luck (which the trainer enables) this is close to exact.

**Nothing it computes is ever reported to the engine.** The engine's `BattleDelegate` is a single
shared component that always rolls real dice; no AI can override it. This model only ranks candidate
moves before one is chosen and submitted for real.

Not modelled, deliberately: AA fire before combat, exact artillery-pairing support rules, multi-die
choose-best mechanics, and mid-battle retreat timing.

`combat/UnitProfile` caches only the stats that do not depend on the owning player (hit points,
first-strike, air/sea/infrastructure flags, TUV). Attack, defense, rolls and movement are read live,
because tech advances change them mid-game and a cache would go stale.

`combat/AirReach` precomputes "which of our air can strike here" so the search can *choose* targets
that only become profitable once air support is counted. Before it existed, air was a post-hoc
reinforcement layer that never influenced target selection.

## Materialization

| Class | Role |
| --- | --- |
| `translate/RootMoveMaterializer` | Turns the chosen `CombinedMove` into real `Unit`/`Route`/`MoveDescription` calls. The only search-side class that touches engine objects. |
| `translate/AirCombatPlanner` | Flies air into combat at full range: land/amphibious support, undefended enemy sea zones, and a strength-aware all-or-nothing pass on escorted fleets. Runs on engine objects because range, multi-hop routing and landing feasibility are far more reliable via `GameMap.getRouteForUnit` than re-derived in the abstraction. |
| `translate/AirLandingPlanner` | Brings stranded planes home in the noncombat phase. Without it, `AirThatCantLandUtil` silently destroys them at end of turn, which would make attacking with air strictly *worse* than leaving it idle. |
| `translate/PurchaseMaterializer` | Submits the purchase plan; a delegate rejection is logged, never thrown. |
| `translate/PlaceMaterializer` | Offers the purchased pool territory-by-territory and places whatever `getPlaceableUnits` reports as legal. Anything unplaceable is left unplaced, never a crash. |

The consistent rule across all five: **the engine's own validation is the ground truth.** A rejected
move or purchase means no action that turn, never an exception.

## Purchase

`purchase/PurchasePlanner` is an explicit placeholder, not the real design. It restricts to production
rules whose every result is a land *or air* combat unit, spends a bounded share on air first, then
round-robins land units cheapest-first until nothing affordable remains.

It **excludes sea units, transports, and factories** — sea placement needs adjacent-water handling
that was never built. The knock-on is significant: the AI can only field transports it never lost, and
`purchase.navyBias` was dropped from the weight vector for want of a consumer
([BACKLOG.md](../../../../../../../BACKLOG.md) items 12 and 13).

## Learning

`ClaudeBrain` holds one `PowerMind` per power — a `base` weight vector plus the current Gaussian
`delta` candidate — and runs a (1+1)-ES across self-play games. A candidate (`base + delta`) plays
`BATCH_SIZE = 6` full games; if its mean end-game fitness beats the running EMA incumbent it is
adopted (`base += delta`), otherwise reverted. Either way a fresh delta is drawn.

Fitness is `ClaudeScore` — the end-of-game board state alone, with **fixed** coefficients
(`0.55 · TUV + 0.30 · production + 0.15 · victory cities`). The learned vector therefore tunes only
*how* the AI plays toward a fixed objective; it cannot reshape its own yardstick.

---

## Files not compiled

`build.sh` compiles an explicit list. In this package, `ClaudeScore`, `ClaudePostures`,
`ClaudeProData`, `ClaudeSelectiveTactics` and `ClaudeTargetWeights` are **decompiled engine classes
kept for reference** — their compiled forms already live in the game jar. `ClaudeScore` in particular
is the live fitness function; read it here, but editing it has no effect unless you add it to
`SOURCES` in `build.sh`.
