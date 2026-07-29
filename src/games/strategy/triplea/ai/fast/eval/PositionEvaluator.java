package games.strategy.triplea.ai.fast.eval;

import games.strategy.engine.data.GamePlayer;
import games.strategy.engine.data.RelationshipTracker;
import games.strategy.triplea.ai.fast.board.SearchState;
import games.strategy.triplea.ai.fast.board.TerritoryGraph;
import games.strategy.triplea.ai.fast.combat.UnitProfile;

/**
 * Static leaf evaluation of a {@link SearchState} from a fixed viewer's perspective — higher is
 * better for the viewer. This is what the negamax search returns at its horizon; it works purely on
 * the int-count snapshot (never live {@code GameData}), so it can be called cheaply thousands of
 * times per turn.
 *
 * <p>The model is a two-sided material + territory sum: every player is tagged {@code +1} (viewer or
 * its allies), {@code -1} (at war with the viewer), or {@code 0} (neutral) in {@link #sideArray}, and
 * the score is the signed sum of unit TUV plus owned-territory value plus two positional terms
 * (factory-holding and forward-unit pressure). This mirrors the "us minus everyone else" framing the
 * end-of-game {@code ClaudeScore} fitness uses.
 *
 * <p><b>Learned weights (M5).</b> The five coefficients come from {@link EvalWeights}, tuned per power
 * by the {@code ClaudeBrain} (1+1)-ES. Defaults reproduce the pre-M5 fixed eval (material 1, territory
 * 1, victory-city 3) plus the two new terms. These shape the search's <i>proxy</i> objective only; the
 * fitness the ES is scored on stays fixed, so tuning them cannot game the yardstick.
 *
 * <p><b>Baseline rebasing.</b> The raw signed sum is dominated by the static side imbalance — on the
 * global map the Allied coalition owns far more than the 3 Axis powers, so an Axis viewer's raw value
 * is legitimately a large negative even in a balanced game. That constant offset is identical at every
 * leaf of one search, so it cancels in the negamax argmax and never changes the chosen move — but it
 * made the logged {@code value=} uninterpretable and left the alpha-beta window off-center.
 * {@link #rebaseTo} records the root's raw value as a baseline that {@link #evaluate} subtracts, so the
 * search reports the viewer's <i>net swing</i> this turn. Subtracting a constant preserves the argmax
 * and all pruning exactly.
 */
public final class PositionEvaluator {
    private final TerritoryGraph graph;
    private final UnitProfile profile;
    private final int[] side; // indexed by player index: +1 ours/allied, -1 enemy, 0 neutral
    private final double materialWeight;
    private final double productionWeight;
    private final double victoryCityWeight;
    private final double placementCapacity;
    private final double frontPressure;
    private double baseline = 0.0;

    public PositionEvaluator(TerritoryGraph graph, UnitProfile profile, int[] side, EvalWeights weights) {
        this.graph = graph;
        this.profile = profile;
        this.side = side;
        this.materialWeight = weights.materialWeight;
        this.productionWeight = weights.productionWeight;
        this.victoryCityWeight = weights.victoryCityWeight;
        this.placementCapacity = weights.placementCapacity;
        this.frontPressure = weights.frontPressure;
    }

    /**
     * Records {@code rootState}'s raw value as the baseline all later {@link #evaluate} calls subtract,
     * so reported values are net-swings relative to the start of this turn rather than absolute board
     * totals. Call once on the root state before searching.
     */
    public void rebaseTo(SearchState rootState) {
        this.baseline = evaluateRaw(rootState);
    }

    /** Baseline-relative position value from the viewer's perspective (positive = good for viewer). */
    public double evaluate(SearchState state) {
        return evaluateRaw(state) - baseline;
    }

    /** Absolute (un-rebased) signed material + territory + positional sum from the viewer's perspective. */
    public double evaluateRaw(SearchState state) {
        int n = graph.size();
        int players = graph.playerCount();
        int types = graph.unitTypeCount();
        double materialSum = 0.0;
        double productionSum = 0.0;
        double victoryCitySum = 0.0;
        int placementCount = 0; // signed count of territories where the owner holds a factory
        double pressureCount = 0.0; // signed count of forward (enemy-adjacent) non-infrastructure units
        for (int t = 0; t < n; t++) {
            int o = state.owner(t);
            if (o >= 0 && side[o] != 0) {
                productionSum += side[o] * graph.production(t);
                victoryCitySum += side[o] * graph.victoryCity(t);
                if (holdsFactory(state, t, o, types)) {
                    placementCount += side[o];
                }
            }
            // Which sides own an adjacent territory — a unit is "forward" if it faces an enemy-owned one.
            boolean adjPlus = false;
            boolean adjMinus = false;
            for (int nb : graph.neighbors(t)) {
                int no = state.owner(nb);
                if (no >= 0) {
                    int ns = side[no];
                    if (ns > 0) {
                        adjPlus = true;
                    } else if (ns < 0) {
                        adjMinus = true;
                    }
                }
            }
            for (int p = 0; p < players; p++) {
                int s = side[p];
                if (s == 0) {
                    continue;
                }
                boolean facesEnemy = (s > 0 && adjMinus) || (s < 0 && adjPlus);
                for (int ty = 0; ty < types; ty++) {
                    int c = state.unitCount(t, p, ty);
                    if (c > 0) {
                        materialSum += s * (double) c * profile.tuv(ty);
                        if (facesEnemy && !profile.isInfrastructure(ty)) {
                            pressureCount += s * (double) c;
                        }
                    }
                }
            }
        }
        return materialWeight * materialSum
                + productionWeight * productionSum
                + victoryCityWeight * victoryCitySum
                + placementCapacity * placementCount
                + frontPressure * pressureCount;
    }

    /** True if owner {@code o} holds at least one unit able to produce units in territory {@code t}. */
    private boolean holdsFactory(SearchState state, int t, int o, int types) {
        for (int ty = 0; ty < types; ty++) {
            if (graph.canProduceUnits(ty) && state.unitCount(t, o, ty) > 0) {
                return true;
            }
        }
        return false;
    }

    /**
     * Builds the per-player side tag array for a viewer: {@code +1} for the viewer and its allies,
     * {@code -1} for powers at war with the viewer, {@code 0} for everyone else (neutrals).
     */
    public static int[] sideArray(TerritoryGraph graph, RelationshipTracker rel, GamePlayer viewer) {
        int[] side = new int[graph.playerCount()];
        for (int p = 0; p < side.length; p++) {
            GamePlayer gp = graph.player(p);
            if (gp.equals(viewer) || rel.isAllied(gp, viewer)) {
                side[p] = 1;
            } else if (rel.isAtWar(viewer, gp)) {
                side[p] = -1;
            } else {
                side[p] = 0;
            }
        }
        return side;
    }
}
