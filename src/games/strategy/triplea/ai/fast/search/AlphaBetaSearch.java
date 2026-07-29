package games.strategy.triplea.ai.fast.search;

import games.strategy.engine.data.GameData;
import games.strategy.engine.data.RelationshipTracker;
import games.strategy.triplea.ai.fast.board.BoardSnapshot;
import games.strategy.triplea.ai.fast.board.SearchState;
import games.strategy.triplea.ai.fast.board.TerritoryGraph;
import games.strategy.triplea.ai.fast.combat.AirReach;
import games.strategy.triplea.ai.fast.combat.UnitProfile;
import games.strategy.triplea.ai.fast.eval.EvalWeights;
import games.strategy.triplea.ai.fast.eval.PositionEvaluator;
import games.strategy.triplea.ai.fast.tactics.CombinedMove;
import games.strategy.triplea.ai.fast.tactics.TacticMove;
import games.strategy.triplea.ai.fast.tactics.TacticMoveGenerator;

import java.util.ArrayList;
import java.util.List;

/**
 * Real iterative-deepening negamax with alpha-beta pruning over the combat-move phase. A "ply" is one
 * player-turn's worth of tactics; plies alternate between the viewer (maximizer) and the enemy
 * coalition modelled as a single minimizer (see {@link PositionEvaluator} and
 * {@link TacticMoveGenerator#coalitionResponse}). The search recurses on a mutable {@link SearchState}
 * via {@link MoveApplier}'s make/unmake — no {@code GameData} cloning — and scores leaves with the
 * static {@link PositionEvaluator}.
 *
 * <p><b>Depth is a first-class, arbitrary knob.</b> {@code maxDepth} is the number of plies searched;
 * set it with {@code -Dclaude.ai.searchDepth=N} (default {@value #DEFAULT_MAX_DEPTH}) or the
 * {@link #AlphaBetaSearch(int)} constructor. Depth 1 = "our move, evaluated statically"; depth 2 =
 * "our move + the coalition's best reply"; higher = more alternating turns of lookahead. Iterative
 * deepening runs 1..maxDepth, stopping early only if the wall-clock time budget is exhausted, and the
 * previous iteration's best move is searched first to sharpen pruning.
 *
 * <p>Branching is kept tractable by generating a small diverse candidate set at viewer plies
 * (greedy / greedy+joint / aggressive / pass) and a single pessimistic reply at coalition plies, so
 * raising the depth grows the tree by roughly the viewer branching factor per two plies — deep search
 * stays affordable.
 */
public final class AlphaBetaSearch {
    private static final int DEFAULT_MAX_DEPTH = 2;
    private static final double INF = Double.POSITIVE_INFINITY;

    private final int maxDepth;

    public AlphaBetaSearch() {
        this(Integer.getInteger("claude.ai.searchDepth", DEFAULT_MAX_DEPTH));
    }

    public AlphaBetaSearch(int maxDepth) {
        this.maxDepth = Math.max(1, maxDepth);
    }

    public SearchResult findBestCombatMove(
            GameData data, BoardSnapshot snapshot, long timeBudgetMs, EvalWeights weights) {
        long deadline = System.currentTimeMillis() + Math.max(0, timeBudgetMs);
        TerritoryGraph graph = snapshot.graph;
        SearchState state = snapshot.state;
        UnitProfile profile = UnitProfile.forGame(data, graph);
        RelationshipTracker rel = data.getRelationshipTracker();
        int[] side = PositionEvaluator.sideArray(graph, rel, snapshot.viewer);
        PositionEvaluator eval = new PositionEvaluator(graph, profile, side, weights);
        // Report net swings relative to the start-of-turn position rather than absolute board totals,
        // which are dominated by the static side imbalance (deeply negative for the outnumbered Axis).
        // A constant baseline cancels in the negamax argmax, so this changes no move, only the scale.
        eval.rebaseTo(state);
        int viewerIdx = snapshot.viewerIndex;
        // Which of each side's air can strike where — folded into battle resolution so the search can
        // pick targets that only become profitable with air support. Air positions don't change during
        // the combat search (it moves only land/sea), so this is computed once and reused at every node.
        AirReach airReach = AirReach.compute(graph, state, profile, side);

        long[] nodes = new long[1];
        List<CombinedMove> rootCandidates =
                TacticMoveGenerator.viewerCandidates(graph, state, profile, side, viewerIdx, airReach);

        CombinedMove bestMove = rootCandidates.get(0);
        double bestValue = -INF;
        int depthReached = 0;
        // Root-only combat willingness: a learned bonus added to any move that actually acts, so the AI
        // will commit to marginally-negative attacks (aggressionBias>0) or hold for a cleaner one (<0).
        // Applied to move SELECTION only, never to the alpha-beta window or the recursive negamax — the
        // pruning bounds stay on true values so cutoffs remain sound, and the opponent model is unbiased.
        double aggression = weights.aggressionBias;

        for (int depth = 1; depth <= maxDepth; depth++) {
            if (depth > 1 && System.currentTimeMillis() >= deadline) {
                break;
            }
            moveToFront(rootCandidates, bestMove);

            double alpha = -INF; // true-value pruning window
            double bestSelection = -INF; // aggression-adjusted selection score
            double bestSelectionValue = -INF; // true value of the currently-selected move (for reporting)
            CombinedMove iterationBestMove = rootCandidates.get(0);
            for (CombinedMove candidate : rootCandidates) {
                MoveApplier.Undo undo = MoveApplier.apply(state, graph, profile, candidate, side, airReach);
                double value =
                        -negamax(graph, state, profile, side, eval, airReach, viewerIdx, -1, depth - 1, -INF, -alpha, deadline, nodes);
                MoveApplier.revert(state, undo);
                nodes[0]++;
                double selection = value + (acts(candidate) ? aggression : 0.0);
                if (selection > bestSelection) {
                    bestSelection = selection;
                    bestSelectionValue = value;
                    iterationBestMove = candidate;
                }
                if (value > alpha) {
                    alpha = value;
                }
                if (depth > 1 && System.currentTimeMillis() >= deadline) {
                    break;
                }
            }
            bestMove = iterationBestMove;
            bestValue = bestSelectionValue;
            depthReached = depth;
        }
        return new SearchResult(bestMove, depthReached, (int) Math.min(Integer.MAX_VALUE, nodes[0]), bestValue);
    }

    /**
     * Negamax value from the perspective of the side to move. {@code moverSign} is +1 for a viewer
     * ply, -1 for a coalition ply; the leaf value is the viewer-perspective {@link PositionEvaluator}
     * score multiplied by that sign.
     */
    private double negamax(
            TerritoryGraph graph,
            SearchState state,
            UnitProfile profile,
            int[] side,
            PositionEvaluator eval,
            AirReach airReach,
            int viewerIdx,
            int moverSign,
            int remaining,
            double alpha,
            double beta,
            long deadline,
            long[] nodes) {
        nodes[0]++;
        if (remaining == 0 || System.currentTimeMillis() >= deadline) {
            return moverSign * eval.evaluate(state);
        }

        List<CombinedMove> candidates;
        if (moverSign > 0) {
            candidates = TacticMoveGenerator.viewerCandidates(graph, state, profile, side, viewerIdx, airReach);
        } else {
            candidates = new ArrayList<>(1);
            candidates.add(TacticMoveGenerator.coalitionResponse(graph, state, profile, side, airReach));
        }

        double best = -INF;
        for (CombinedMove candidate : candidates) {
            MoveApplier.Undo undo = MoveApplier.apply(state, graph, profile, candidate, side, airReach);
            double value =
                    -negamax(graph, state, profile, side, eval, airReach, viewerIdx, -moverSign, remaining - 1, -beta, -alpha, deadline, nodes);
            MoveApplier.revert(state, undo);
            if (value > best) {
                best = value;
            }
            if (best > alpha) {
                alpha = best;
            }
            if (alpha >= beta) {
                break; // beta cutoff
            }
        }
        return best == -INF ? moverSign * eval.evaluate(state) : best;
    }

    /** True if the combined move actually does something (any tactic with a real destination). */
    private static boolean acts(CombinedMove move) {
        for (TacticMove m : move.moves) {
            if (m.dstTerritory >= 0) {
                return true;
            }
        }
        return false;
    }

    private static void moveToFront(List<CombinedMove> candidates, CombinedMove move) {
        int idx = -1;
        for (int i = 0; i < candidates.size(); i++) {
            if (candidates.get(i) == move) {
                idx = i;
                break;
            }
        }
        if (idx > 0) {
            candidates.remove(idx);
            candidates.add(0, move);
        }
    }
}
