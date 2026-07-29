package games.strategy.triplea.ai.fast;

import games.strategy.engine.data.GameData;
import games.strategy.engine.data.GamePlayer;
import games.strategy.engine.data.GameState;
import games.strategy.engine.framework.GameShutdownRegistry;
import games.strategy.triplea.ai.AbstractAi;
import games.strategy.triplea.ai.fast.board.BoardSnapshot;
import games.strategy.triplea.ai.fast.classify.FrontClassifier;
import games.strategy.triplea.ai.fast.classify.TerritoryRole;
import games.strategy.triplea.ai.fast.eval.EvalWeights;
import games.strategy.triplea.ai.fast.purchase.PurchasePlanner;
import games.strategy.triplea.ai.fast.search.AlphaBetaSearch;
import games.strategy.triplea.ai.fast.search.SearchResult;
import games.strategy.triplea.ai.fast.tactics.CombinedMove;
import games.strategy.triplea.ai.fast.tactics.Tactic;
import games.strategy.triplea.ai.fast.tactics.TacticMove;
import games.strategy.triplea.ai.fast.tactics.TacticMoveGenerator;
import games.strategy.triplea.ai.fast.translate.AirCombatPlanner;
import games.strategy.triplea.ai.fast.translate.AirLandingPlanner;
import games.strategy.triplea.ai.fast.translate.PlaceMaterializer;
import games.strategy.triplea.ai.fast.translate.PurchaseMaterializer;
import games.strategy.triplea.ai.fast.translate.RootMoveMaterializer;
import games.strategy.triplea.delegate.remote.IAbstractPlaceDelegate;
import games.strategy.triplea.delegate.remote.IMoveDelegate;
import games.strategy.triplea.delegate.remote.IPurchaseDelegate;
import games.strategy.triplea.delegate.remote.ITechDelegate;

import java.util.EnumSet;

/**
 * dlsAI-style entry point: extends {@link AbstractAi} directly (bypassing the old
 * {@code AbstractProAi} heuristic pipeline this AI used to ride on). Combat-move and
 * noncombat-move are treated as two independent decisions (each captures its own fresh
 * {@link BoardSnapshot}, since the board can change between them once battles resolve — see the
 * project plan's open risks) rather than one plan cached across both calls.
 *
 * <p>M2 scope: land-only tactics (ATTACK/SPLIT_ATTACK/PASS via {@link AlphaBetaSearch} for combat
 * move, RETREAT/REINFORCE_ONE/PASS via {@link TacticMoveGenerator} directly for noncombat move —
 * no search needed there, see {@code AlphaBetaSearch}'s javadoc). Naval/transport/air tactics are
 * M3. Purchasing (and therefore placement) is still a no-op — M4.
 */
public final class FastAi extends AbstractAi {
    private static final long COMBAT_MOVE_BUDGET_MS =
            Long.getLong("claude.ai.combatMoveBudgetMs", 15_000L);

    private final ClaudeBrain brain = new ClaudeBrain();
    private final AlphaBetaSearch search = new AlphaBetaSearch();
    private final RootMoveMaterializer materializer = new RootMoveMaterializer();
    private final AirCombatPlanner airCombatPlanner = new AirCombatPlanner();
    private final AirLandingPlanner airLandingPlanner = new AirLandingPlanner();
    private final PurchasePlanner purchasePlanner = new PurchasePlanner();
    private final PurchaseMaterializer purchaseMaterializer = new PurchaseMaterializer();
    private final PlaceMaterializer placeMaterializer = new PlaceMaterializer();
    private boolean gameFinished = false;
    private double firstScore = Double.NaN;

    public FastAi(String name, String type) {
        super(name, type);
        GameShutdownRegistry.registerShutdownAction(this::onShutdown);
    }

    @Override
    protected void tech(ITechDelegate techDelegate, GameData data, GamePlayer player) {
        // no-op: research is out of scope for v1
    }

    @Override
    protected void purchase(boolean bid, int pus, IPurchaseDelegate delegate, GameData data, GamePlayer player) {
        if (bid || pus <= 0) {
            return; // no bid-purchase logic in the M4 placeholder
        }
        try {
            BoardSnapshot snapshot = BoardSnapshot.capture(data, player);
            EvalWeights weights = brain.evalWeights(player.getName());
            PurchasePlanner.Plan plan =
                    purchasePlanner.plan(data, player, snapshot.graph, snapshot.state, pus, roundOf(data), weights);
            purchaseMaterializer.submit(plan, delegate);
            ClaudeBrain.log(
                    String.format(
                            "purchase: %s pus=%d spent=%d items=%d air=%d rules=%d",
                            player.getName(), pus, plan.spent, plan.itemCount, plan.airCount, plan.rules.size()));
        } catch (RuntimeException e) {
            ClaudeBrain.logError("purchase", e);
        }
    }

    @Override
    protected void move(boolean nonCombat, IMoveDelegate delegate, GameData data, GamePlayer player) {
        try {
            BoardSnapshot snapshot = BoardSnapshot.capture(data, player);
            EnumSet<TerritoryRole>[] roles = FrontClassifier.classify(data, snapshot);
            if (Double.isNaN(firstScore)) {
                double score = ClaudeScore.compute(data, player);
                if (!Double.isNaN(score)) {
                    firstScore = score;
                }
            }

            if (!nonCombat) {
                EvalWeights weights = brain.evalWeights(player.getName());
                SearchResult result = search.findBestCombatMove(data, snapshot, COMBAT_MOVE_BUDGET_MS, weights);
                materializer.submitCombatMoves(result.bestCombinedMove, delegate, data, player, snapshot.graph);
                // Air flies its full range into the just-submitted assaults (and onto undefended enemy
                // ships); AirLandingPlanner brings the survivors home in the noncombat phase below.
                airCombatPlanner.planAndSubmit(result.bestCombinedMove, delegate, data, player, snapshot.graph);
                logMoveSummary(
                        player, false, roles, result.bestCombinedMove, result.depthReached, result.nodesVisited, result.score);
            } else {
                // Land any plane that can't stay where it ended up (captured/enemy territory, open sea)
                // before the rest of the noncombat move, so the engine never destroys it at end of turn.
                airLandingPlanner.landStrandedAir(delegate, data, player);
                CombinedMove move = TacticMoveGenerator.generateNonCombatMove(data, snapshot, roles);
                materializer.submitNonCombatMoves(move, delegate, data, player, snapshot.graph);
                logMoveSummary(player, true, roles, move, 1, move.moves.size(), move.score);
            }
        } catch (RuntimeException e) {
            ClaudeBrain.logError("move", e);
        }
    }

    @Override
    protected void place(boolean bid, IAbstractPlaceDelegate delegate, GameState state, GamePlayer player) {
        try {
            placeMaterializer.place(delegate, state, player, bid);
        } catch (RuntimeException e) {
            ClaudeBrain.logError("place", e);
        }
    }

    private void logMoveSummary(
            GamePlayer player,
            boolean nonCombat,
            EnumSet<TerritoryRole>[] roles,
            CombinedMove move,
            int depthReached,
            int nodesVisited,
            double searchValue) {
        int front = 0;
        int reinforcement = 0;
        int supply = 0;
        for (EnumSet<TerritoryRole> r : roles) {
            if (r.contains(TerritoryRole.FRONT_LAND) || r.contains(TerritoryRole.FRONT_SEA)) {
                front++;
            }
            if (r.contains(TerritoryRole.REINFORCEMENT)) {
                reinforcement++;
            }
            if (r.contains(TerritoryRole.SUPPLY)) {
                supply++;
            }
        }
        long acted = move.moves.stream().filter(m -> m.dstTerritory >= 0).count();
        int nAtk = 0;
        int nSplit = 0;
        int nSea = 0;
        int nAmp = 0;
        int nLoad = 0;
        for (TacticMove m : move.moves) {
            switch (m.tactic) {
                case ATTACK -> nAtk++;
                case SPLIT_ATTACK -> nSplit++;
                case SEA_ATTACK -> nSea++;
                case AMPHIBIOUS -> nAmp++;
                case LOAD_AND_SAIL -> nLoad++;
                default -> {}
            }
        }
        ClaudeBrain.log(
                String.format(
                        "move: %s nonCombat=%s front=%d reinforcement=%d supply=%d acted=%d/%d"
                                + " tac=A%d/SP%d/SEA%d/AMP%d/LOAD%d score=%.2f value=%.2f depth=%d nodes=%d",
                        player.getName(),
                        nonCombat,
                        front,
                        reinforcement,
                        supply,
                        acted,
                        move.moves.size(),
                        nAtk,
                        nSplit,
                        nSea,
                        nAmp,
                        nLoad,
                        move.score,
                        searchValue,
                        depthReached,
                        nodesVisited));
    }

    @Override
    public void stopGame() {
        finishLearning();
        super.stopGame();
    }

    private void onShutdown() {
        finishLearning();
    }

    private synchronized void finishLearning() {
        if (gameFinished) {
            return;
        }
        gameFinished = true;
        try {
            GameData data = getGameData();
            GamePlayer player = getGamePlayer();
            if (data == null || player == null) {
                return;
            }
            double finalScore = ClaudeScore.compute(data, player);
            if (!Double.isNaN(finalScore)) {
                brain.finishGame(powerName(player), roundOf(data), firstScore, finalScore);
            }
        } catch (RuntimeException e) {
            ClaudeBrain.logError("finishLearning", e);
        }
    }

    private static String powerName(GamePlayer player) {
        return player == null ? "unknown" : player.getName();
    }

    private static int roundOf(GameData data) {
        try {
            return data.getSequence().getRound();
        } catch (RuntimeException e) {
            return 1;
        }
    }
}
