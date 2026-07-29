package games.strategy.triplea.ai.fast.tactics;

import games.strategy.engine.data.GameData;
import games.strategy.engine.data.GamePlayer;
import games.strategy.engine.data.RelationshipTracker;
import games.strategy.triplea.ai.fast.ClaudeBrain;
import games.strategy.triplea.ai.fast.board.BoardSnapshot;
import games.strategy.triplea.ai.fast.board.SearchState;
import games.strategy.triplea.ai.fast.board.TerritoryGraph;
import games.strategy.triplea.ai.fast.classify.TerritoryRole;
import games.strategy.triplea.ai.fast.combat.AirReach;
import games.strategy.triplea.ai.fast.combat.DeterministicCombatModel;
import games.strategy.triplea.ai.fast.combat.DeterministicCombatModel.BattleResult;
import games.strategy.triplea.ai.fast.combat.UnitProfile;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.EnumSet;
import java.util.List;

/**
 * Generates the bounded, per-territory candidate tactics the paper's move-generation reduction is
 * built on. Two entry points matching the engine's two move-phase calls (see the plan's decision
 * to run them as independent decisions, since the board can change between them): combat-move
 * generates ATTACK/SPLIT_ATTACK/PASS for FRONT_LAND territories; noncombat-move generates
 * RETREAT/PASS for FRONT_LAND territories and REINFORCE_ONE/REINFORCE_HOLD for
 * REINFORCEMENT/SUPPLY territories. Scoring weights below are deliberately simple fixed constants
 * for M2 — {@link games.strategy.triplea.ai.fast.ClaudeBrain} takes over tuning them in M5.
 */
public final class TacticMoveGenerator {
    private static final double W_TUV = 1.0;
    private static final double W_CAPTURE = 0.5;
    private static final double W_VICTORY_CITY = 3.0;
    private static final double W_CEDE = 0.5;
    private static final double REINFORCE_BONUS = 1.0;
    private static final int REINFORCE_BFS_RADIUS = 8;
    private static final int MAX_TRANSPORT_HOPS_FALLBACK = 2;

    private TacticMoveGenerator() {}

    public static CombinedMove generateCombatMove(GameData data, BoardSnapshot snapshot, EnumSet<TerritoryRole>[] roles) {
        TerritoryGraph graph = snapshot.graph;
        SearchState state = snapshot.state;
        UnitProfile profile = UnitProfile.forGame(data, graph);
        RelationshipTracker rel = data.getRelationshipTracker();
        GamePlayer viewer = snapshot.viewer;

        List<TacticMove> moves = new ArrayList<>();
        double total = 0;
        for (int t = 0; t < graph.size(); t++) {
            if (!roles[t].contains(TerritoryRole.FRONT_LAND)) {
                continue;
            }
            TacticMove chosen = bestCombatOption(graph, state, profile, rel, viewer, t);
            moves.add(chosen);
            total += chosen.scoreDelta;
        }
        return new CombinedMove(moves, total);
    }

    public static CombinedMove generateNonCombatMove(GameData data, BoardSnapshot snapshot, EnumSet<TerritoryRole>[] roles) {
        TerritoryGraph graph = snapshot.graph;
        SearchState state = snapshot.state;
        UnitProfile profile = UnitProfile.forGame(data, graph);
        RelationshipTracker rel = data.getRelationshipTracker();
        GamePlayer viewer = snapshot.viewer;
        int viewerIdx = graph.indexOf(viewer);
        int[] nextHopTowardFront = nextHopTowardNearestFront(graph, state, rel, viewer, roles);

        List<TacticMove> moves = new ArrayList<>();
        double total = 0;

        // Transport pass: stage amphibious assaults. For every sea zone holding our transports with
        // spare capacity, load troops off an adjacent friendly coast and sail them to a sea zone next
        // to an enemy coast, so next turn's combat-move AMPHIBIOUS generator can assault from there.
        // Runs before the land pass and claims each load-source territory so the same troops aren't
        // also marched inland by the reinforcement logic below.
        boolean[] claimed = new boolean[graph.size()];
        int capZones = 0;
        int reachZones = 0;
        int loadZones = 0;
        for (int sz = 0; sz < graph.size(); sz++) {
            if (!graph.isWater(sz)) {
                continue;
            }
            int spare = spareTransportCapacity(graph, state, profile, viewerIdx, sz);
            if (spare <= 0) {
                continue;
            }
            capZones++;
            int maxHops = maxTransportMovement(graph, state, profile, viewer, viewerIdx, sz);
            int[] waterPath = waterPathToEnemyCoast(graph, state, rel, viewer, sz, maxHops);
            if (waterPath == null) {
                continue; // no enemy coast reachable this turn — don't strand troops mid-ocean
            }
            reachZones++;
            TacticMove load = buildLoadAndSail(graph, state, profile, rel, viewer, viewerIdx, sz, spare, waterPath);
            if (load != null) {
                loadZones++;
                moves.add(load);
                total += load.scoreDelta;
                claimed[load.srcTerritory] = true;
            }
        }
        if (reachZones > 0 || loadZones > 0) {
            ClaudeBrain.log(
                    String.format(
                            "transport-scan: %s capZones=%d reachZones=%d loadZones=%d",
                            viewer.getName(), capZones, reachZones, loadZones));
        }

        for (int t = 0; t < graph.size(); t++) {
            if (claimed[t]) {
                continue;
            }
            TacticMove chosen;
            if (roles[t].contains(TerritoryRole.FRONT_LAND)) {
                chosen = bestRetreatOption(graph, state, profile, rel, viewer, t);
            } else if (roles[t].contains(TerritoryRole.REINFORCEMENT) || roles[t].contains(TerritoryRole.SUPPLY)) {
                chosen = bestReinforceOption(graph, state, profile, viewer, t, nextHopTowardFront[t]);
            } else {
                continue;
            }
            moves.add(chosen);
            total += chosen.scoreDelta;
        }
        return new CombinedMove(moves, total);
    }

    /**
     * Builds a LOAD_AND_SAIL for a sea zone already known to hold spare-capacity transports
     * ({@code spare}) with an enemy coast reachable along {@code waterPath}: load troops off the best
     * adjacent friendly coast and sail there. Returns null only when no adjacent friendly coast has
     * loadable troops — we never load troops into open water with nothing to assault next turn.
     */
    private static TacticMove buildLoadAndSail(
            TerritoryGraph graph,
            SearchState state,
            UnitProfile profile,
            RelationshipTracker rel,
            GamePlayer viewer,
            int viewerIdx,
            int seaZone,
            int spare,
            int[] waterPath) {
        // Best adjacent friendly coast to load from = the one we can pull the most troops off of.
        // Ranking by loadable-troop count keeps this simple and always picks a coast whenever one has
        // any embarkable units (the transports get filled regardless of unit mix).
        int bestLand = -1;
        int[] bestTroops = null;
        int bestTroopCount = 0;
        for (int nb : graph.neighbors(seaZone)) {
            if (graph.isWater(nb) || state.owner(nb) != viewerIdx) {
                continue;
            }
            int[] troops = loadableTroops(graph, state, profile, viewerIdx, nb, spare);
            int count = totalCount(troops);
            if (count > bestTroopCount) {
                bestTroopCount = count;
                bestLand = nb;
                bestTroops = troops;
            }
        }
        if (bestLand < 0) {
            return null;
        }
        int[] via = new int[waterPath.length + 1];
        via[0] = bestLand;
        System.arraycopy(waterPath, 0, via, 1, waterPath.length);
        int staging = via[via.length - 1];
        double score = invasionValue(graph, state, rel, viewer, staging);
        return TacticMove.loadAndSail(bestLand, staging, bestTroops, score, viewerIdx, via);
    }

    /** Total transport capacity in a sea zone minus what our already-loaded troops there occupy. */
    private static int spareTransportCapacity(
            TerritoryGraph graph, SearchState state, UnitProfile profile, int viewerIdx, int seaZone) {
        int capacity = 0;
        int used = 0;
        for (int ty = 0; ty < graph.unitTypeCount(); ty++) {
            int n = state.unitCount(seaZone, viewerIdx, ty);
            if (n <= 0) {
                continue;
            }
            if (profile.isTransport(ty)) {
                capacity += n * profile.transportCapacity(ty);
            } else if (profile.isTransportable(ty)) {
                used += n * profile.transportCost(ty); // troops already aboard from a prior turn
            }
        }
        return capacity - used;
    }

    /** Loadable combat troops on a coast, greedily filled up to {@code spareCapacity} cost-units. */
    private static int[] loadableTroops(
            TerritoryGraph graph,
            SearchState state,
            UnitProfile profile,
            int viewerIdx,
            int landTerritory,
            int spareCapacity) {
        int[] eligible = eligibleLandUnits(graph, state, profile, landTerritory, viewerIdx);
        int[] result = new int[eligible.length];
        int remaining = spareCapacity;
        for (int ty = 0; ty < eligible.length; ty++) {
            if (eligible[ty] <= 0 || !profile.isTransportable(ty)) {
                continue;
            }
            int cost = profile.transportCost(ty);
            if (cost <= 0) {
                continue;
            }
            int take = Math.min(eligible[ty], remaining / cost);
            if (take > 0) {
                result[ty] = take;
                remaining -= take * cost;
            }
        }
        return result;
    }

    /** Largest movement among our transports in a sea zone — how far the loaded fleet can sail. */
    private static int maxTransportMovement(
            TerritoryGraph graph, SearchState state, UnitProfile profile, GamePlayer viewer, int viewerIdx, int seaZone) {
        int max = 0;
        for (int ty = 0; ty < graph.unitTypeCount(); ty++) {
            if (!profile.isTransport(ty) || state.unitCount(seaZone, viewerIdx, ty) <= 0) {
                continue;
            }
            int mv = graph.unitType(ty).getUnitAttachment().getMovement(viewer);
            if (mv > max) {
                max = mv;
            }
        }
        return max > 0 ? max : MAX_TRANSPORT_HOPS_FALLBACK;
    }

    /**
     * BFS over water from {@code startSea} (inclusive), up to {@code maxHops} sea-zone steps, for the
     * shortest water path {@code [startSea, ..., staging]} to a sea zone adjacent to an enemy coast,
     * or null if none is reachable. The staging zone is where the loaded transports sit so next turn's
     * AMPHIBIOUS assault can unload onto the adjacent enemy coast.
     */
    private static int[] waterPathToEnemyCoast(
            TerritoryGraph graph,
            SearchState state,
            RelationshipTracker rel,
            GamePlayer viewer,
            int startSea,
            int maxHops) {
        int n = graph.size();
        int[] parent = new int[n];
        int[] dist = new int[n];
        java.util.Arrays.fill(parent, -1);
        java.util.Arrays.fill(dist, -1);
        Deque<Integer> queue = new ArrayDeque<>();
        dist[startSea] = 0;
        queue.add(startSea);
        while (!queue.isEmpty()) {
            int cur = queue.poll();
            // A legal noncombat staging zone is next to an enemy coast but free of enemy ships — moving
            // onto an enemy fleet in noncombat is "advancing to battle", which the engine rejects.
            if (adjacentToEnemyCoast(graph, state, rel, viewer, cur)
                    && !hasHostileUnits(graph, state, rel, viewer, cur)) {
                return reconstructPath(parent, startSea, cur);
            }
            if (dist[cur] >= maxHops) {
                continue;
            }
            for (int nb : graph.neighbors(cur)) {
                if (!graph.isWater(nb) || dist[nb] >= 0) {
                    continue;
                }
                if (hasHostileUnits(graph, state, rel, viewer, nb)) {
                    continue; // can't sail a loaded fleet through an enemy-occupied sea zone in noncombat
                }
                dist[nb] = dist[cur] + 1;
                parent[nb] = cur;
                queue.add(nb);
            }
        }
        return null;
    }

    /** Whether any power at war with the viewer has units in a territory (a sea zone, here). */
    private static boolean hasHostileUnits(
            TerritoryGraph graph, SearchState state, RelationshipTracker rel, GamePlayer viewer, int territory) {
        for (int p = 0; p < graph.playerCount(); p++) {
            GamePlayer owner = graph.player(p);
            if (owner.equals(viewer) || !rel.isAtWar(viewer, owner)) {
                continue;
            }
            if (state.totalUnitCount(territory, p) > 0) {
                return true;
            }
        }
        return false;
    }

    private static boolean adjacentToEnemyCoast(
            TerritoryGraph graph, SearchState state, RelationshipTracker rel, GamePlayer viewer, int seaZone) {
        for (int nb : graph.neighbors(seaZone)) {
            if (graph.isWater(nb)) {
                continue;
            }
            GamePlayer owner = ownerOf(graph, state, nb);
            if (owner != null && rel.isAtWar(viewer, owner)) {
                return true;
            }
        }
        return false;
    }

    /** Production of the strongest enemy coast adjacent to a staging sea zone (a rough invasion value). */
    private static double invasionValue(
            TerritoryGraph graph, SearchState state, RelationshipTracker rel, GamePlayer viewer, int seaZone) {
        double best = 0;
        for (int nb : graph.neighbors(seaZone)) {
            if (graph.isWater(nb)) {
                continue;
            }
            GamePlayer owner = ownerOf(graph, state, nb);
            if (owner != null && rel.isAtWar(viewer, owner)) {
                double value = graph.production(nb) + graph.victoryCity(nb) * W_VICTORY_CITY;
                if (value > best) {
                    best = value;
                }
            }
        }
        return best;
    }

    private static int[] reconstructPath(int[] parent, int start, int end) {
        Deque<Integer> stack = new ArrayDeque<>();
        for (int cur = end; cur != -1; cur = parent[cur]) {
            stack.push(cur);
            if (cur == start) {
                break;
            }
        }
        int[] path = new int[stack.size()];
        for (int i = 0; i < path.length; i++) {
            path[i] = stack.pop();
        }
        return path;
    }

    private static TacticMove bestCombatOption(
            TerritoryGraph graph,
            SearchState state,
            UnitProfile profile,
            RelationshipTracker rel,
            GamePlayer viewer,
            int territory) {
        int viewerIdx = graph.indexOf(viewer);
        int[] eligible = eligibleLandUnits(graph, state, profile, territory, viewerIdx);
        if (isEmpty(eligible)) {
            return TacticMove.pass(territory);
        }

        int bestTarget = -1;
        BattleResult bestResult = null;
        double bestScore = 0.0; // PASS baseline
        boolean bestIsSplit = false;
        for (int nb : graph.neighbors(territory)) {
            if (graph.isWater(nb)) {
                continue;
            }
            GamePlayer nbOwner = ownerOf(graph, state, nb);
            if (nbOwner == null || !rel.isAtWar(viewer, nbOwner)) {
                continue;
            }
            int[] defenders = allEnemyUnits(graph, state, rel, viewer, nb);
            boolean undefended = isEmpty(defenders);
            int[] attackers = undefended ? cheapestOne(profile, eligible) : eligible;
            BattleResult result =
                    DeterministicCombatModel.resolve(
                            graph, profile, viewer, toDouble(attackers), nbOwner, toDouble(defenders));
            double captureValue = (graph.production(nb) + graph.victoryCity(nb) * W_VICTORY_CITY) * W_CAPTURE;
            double score = result.tuvSwing * W_TUV + (result.attackerWins ? captureValue : 0.0);
            if (score > bestScore) {
                bestScore = score;
                bestTarget = nb;
                bestResult = result;
                bestIsSplit = undefended;
            }
        }

        if (bestTarget < 0) {
            return TacticMove.pass(territory);
        }
        int[] sentUnits = bestIsSplit ? cheapestOne(profile, eligible) : eligible;
        return new TacticMove(
                bestIsSplit ? Tactic.SPLIT_ATTACK : Tactic.ATTACK, territory, bestTarget, sentUnits, bestScore);
    }

    private static TacticMove bestRetreatOption(
            TerritoryGraph graph,
            SearchState state,
            UnitProfile profile,
            RelationshipTracker rel,
            GamePlayer viewer,
            int territory) {
        int viewerIdx = graph.indexOf(viewer);
        int[] ourUnits = eligibleLandUnits(graph, state, profile, territory, viewerIdx);
        if (isEmpty(ourUnits)) {
            return TacticMove.pass(territory);
        }

        GamePlayer strongestThreat = null;
        int[] threatUnits = null;
        double threatTuv = -1;
        for (int nb : graph.neighbors(territory)) {
            if (graph.isWater(nb)) {
                continue;
            }
            GamePlayer nbOwner = ownerOf(graph, state, nb);
            if (nbOwner == null || !rel.isAtWar(viewer, nbOwner)) {
                continue;
            }
            int[] units = allEnemyUnits(graph, state, rel, viewer, nb);
            double tuv = sumTuv(profile, units);
            if (tuv > threatTuv) {
                threatTuv = tuv;
                threatUnits = units;
                strongestThreat = nbOwner;
            }
        }

        double captureValue = (graph.production(territory) + graph.victoryCity(territory) * W_VICTORY_CITY) * W_CEDE;
        if (strongestThreat == null || isEmpty(threatUnits)) {
            return TacticMove.pass(territory); // no adjacent threat right now — stay, score 0
        }

        BattleResult ifWeStay =
                DeterministicCombatModel.resolve(
                        graph, profile, strongestThreat, toDouble(threatUnits), viewer, toDouble(ourUnits));
        double stayScore = ifWeStay.attackerWins ? -sumTuv(profile, ourUnits) * W_TUV - captureValue : 0.0;
        if (!ifWeStay.attackerWins) {
            return TacticMove.pass(territory); // we'd hold — don't cede a defensible territory
        }

        int safeNeighbor = safeRearNeighbor(graph, state, rel, viewer, territory);
        if (safeNeighbor < 0) {
            return TacticMove.pass(territory); // nowhere safe to go — stand and fight
        }
        double retreatScore = -captureValue;
        if (retreatScore > stayScore) {
            return new TacticMove(Tactic.RETREAT, territory, safeNeighbor, ourUnits, retreatScore);
        }
        return TacticMove.pass(territory);
    }

    private static TacticMove bestReinforceOption(
            TerritoryGraph graph,
            SearchState state,
            UnitProfile profile,
            GamePlayer viewer,
            int territory,
            int nextHop) {
        int viewerIdx = graph.indexOf(viewer);
        int[] units = eligibleLandUnits(graph, state, profile, territory, viewerIdx);
        if (isEmpty(units) || nextHop < 0) {
            return TacticMove.pass(territory);
        }
        return new TacticMove(Tactic.REINFORCE_ONE, territory, nextHop, units, REINFORCE_BONUS);
    }

    /** BFS from all FRONT_LAND territories outward through our/allied land; parent[] gives the next hop. */
    private static int[] nextHopTowardNearestFront(
            TerritoryGraph graph, SearchState state, RelationshipTracker rel, GamePlayer viewer, EnumSet<TerritoryRole>[] roles) {
        int n = graph.size();
        int[] parent = new int[n];
        java.util.Arrays.fill(parent, -1);
        boolean[] visited = new boolean[n];
        Deque<int[]> queue = new ArrayDeque<>(); // {territory, distance}
        for (int i = 0; i < n; i++) {
            if (roles[i].contains(TerritoryRole.FRONT_LAND)) {
                visited[i] = true;
                queue.add(new int[] {i, 0});
            }
        }
        while (!queue.isEmpty()) {
            int[] cur = queue.poll();
            int t = cur[0];
            int dist = cur[1];
            if (dist >= REINFORCE_BFS_RADIUS) {
                continue;
            }
            for (int nb : graph.neighbors(t)) {
                if (visited[nb] || graph.isWater(nb) || !isOursOrAllied(state, graph, rel, viewer, nb)) {
                    continue;
                }
                visited[nb] = true;
                parent[nb] = t; // t is one step closer to the originating front
                queue.add(new int[] {nb, dist + 1});
            }
        }
        return parent;
    }

    private static int safeRearNeighbor(
            TerritoryGraph graph, SearchState state, RelationshipTracker rel, GamePlayer viewer, int territory) {
        int best = -1;
        int bestProduction = -1;
        for (int nb : graph.neighbors(territory)) {
            if (graph.isWater(nb) || !isOursOrAllied(state, graph, rel, viewer, nb)) {
                continue;
            }
            boolean nbIsFront = false;
            for (int nbnb : graph.neighbors(nb)) {
                GamePlayer o = ownerOf(graph, state, nbnb);
                if (!graph.isWater(nbnb) && o != null && rel.isAtWar(viewer, o)) {
                    nbIsFront = true;
                    break;
                }
            }
            if (nbIsFront) {
                continue;
            }
            if (graph.production(nb) > bestProduction) {
                bestProduction = graph.production(nb);
                best = nb;
            }
        }
        return best;
    }

    public static int[] eligibleLandUnits(
            TerritoryGraph graph, SearchState state, UnitProfile profile, int territory, int playerIdx) {
        int[] counts = new int[graph.unitTypeCount()];
        GamePlayer player = graph.player(playerIdx);
        for (int ty = 0; ty < counts.length; ty++) {
            if (!profile.isLandCombatUnit(ty)) {
                continue;
            }
            int n = state.unitCount(territory, playerIdx, ty);
            if (n <= 0) {
                continue;
            }
            var ua = graph.unitType(ty).getUnitAttachment();
            if (ua.getMovement(player) <= 0) {
                continue;
            }
            // AA guns (and anything else with no offensive or defensive value) contribute nothing
            // to combat and, per the engine, can't be sent on a combat move at all.
            if (ua.getAttack(player) <= 0 && ua.getDefense(player) <= 0) {
                continue;
            }
            counts[ty] = n;
        }
        return counts;
    }

    public static int[] allEnemyUnits(
            TerritoryGraph graph, SearchState state, RelationshipTracker rel, GamePlayer viewer, int territory) {
        int[] counts = new int[graph.unitTypeCount()];
        for (int p = 0; p < graph.playerCount(); p++) {
            GamePlayer owner = graph.player(p);
            if (owner.equals(viewer) || !rel.isAtWar(viewer, owner)) {
                continue;
            }
            for (int ty = 0; ty < counts.length; ty++) {
                counts[ty] += state.unitCount(territory, p, ty);
            }
        }
        return counts;
    }

    private static int[] cheapestOne(UnitProfile profile, int[] eligible) {
        int[] result = new int[eligible.length];
        for (int ty : profile.unitTypesByTuvAscending()) {
            if (eligible[ty] > 0) {
                result[ty] = 1;
                return result;
            }
        }
        return result;
    }

    private static GamePlayer ownerOf(TerritoryGraph graph, SearchState state, int territory) {
        int idx = state.owner(territory);
        return idx < 0 ? null : graph.player(idx);
    }

    private static boolean isOursOrAllied(
            SearchState state, TerritoryGraph graph, RelationshipTracker rel, GamePlayer viewer, int territory) {
        GamePlayer owner = ownerOf(graph, state, territory);
        return owner != null && (owner.equals(viewer) || rel.isAllied(owner, viewer));
    }

    public static boolean isEmpty(int[] counts) {
        for (int c : counts) {
            if (c > 0) {
                return false;
            }
        }
        return true;
    }

    private static int totalCount(int[] counts) {
        int total = 0;
        for (int c : counts) {
            total += c;
        }
        return total;
    }

    public static double[] toDouble(int[] counts) {
        double[] out = new double[counts.length];
        for (int i = 0; i < counts.length; i++) {
            out[i] = counts[i];
        }
        return out;
    }

    /**
     * Ground/sea attacker counts plus the moving side's reachable friendly air at {@code target}. Used
     * only to <i>score</i> a candidate attack (and to resolve it in {@link
     * games.strategy.triplea.ai.fast.search.MoveApplier}), so a target that only becomes profitable
     * with air support gets chosen. The air is never stored on the resulting {@code TacticMove} — it
     * flies for real, one plane at a time, in {@code AirCombatPlanner}.
     */
    private static double[] withAir(int[] ground, AirReach airReach, int target, int moverSideSign) {
        double[] out = toDouble(ground);
        if (airReach != null && moverSideSign != 0) {
            int[] air = airReach.support(target, moverSideSign);
            for (int i = 0; i < out.length; i++) {
                out[i] += air[i];
            }
        }
        return out;
    }

    private static double sumTuv(UnitProfile profile, int[] counts) {
        double total = 0;
        for (int i = 0; i < counts.length; i++) {
            total += counts[i] * profile.tuv(i);
        }
        return total;
    }

    // ---------------------------------------------------------------------------------------------
    // Side-based candidate generation for the negamax search. Unlike generateCombatMove above (which
    // reads viewer-specific FrontClassifier roles computed once at the root), these operate on a
    // side[] tag array (+1 ours/allied, -1 enemy, 0 neutral) and the *current* SearchState, so they
    // stay correct at interior search nodes where the board has already been mutated by make/unmake.
    // ---------------------------------------------------------------------------------------------

    /** How willing a generated turn is to attack: greedy passes on non-profitable attacks; aggressive
     * attacks any reachable target so the search can look past the immediate score. */
    public enum Mode {
        GREEDY,
        AGGRESSIVE,
        PASS
    }

    /**
     * The maximizer's (viewer's) candidate turns at a search node: greedy, greedy+joint-attacks,
     * aggressive, and do-nothing. The search evaluates each after the opponent's reply, so diversity
     * here — not the immediate greedy score — is what makes deeper search change the chosen move.
     */
    public static List<CombinedMove> viewerCandidates(
            TerritoryGraph graph, SearchState state, UnitProfile profile, int[] side, int viewerIdx, AirReach airReach) {
        List<CombinedMove> candidates = new ArrayList<>(4);
        CombinedMove greedy = attacksForSide(graph, state, profile, side, 1, viewerIdx, Mode.GREEDY, airReach);
        candidates.add(greedy);
        CombinedMove joints = withJointAttacks(graph, state, profile, side, greedy, viewerIdx, airReach);
        if (joints.score > greedy.score) {
            candidates.add(joints);
        }
        candidates.add(attacksForSide(graph, state, profile, side, 1, viewerIdx, Mode.AGGRESSIVE, airReach));
        candidates.add(new CombinedMove(new ArrayList<>(), 0.0)); // PASS whole phase
        return candidates;
    }

    /**
     * The minimizer's reply: every enemy power's front territories play their best immediate attacks
     * against the viewer's side. This over-models the coalition (all enemies acting in one ply) which
     * is deliberately pessimistic for the defender — a conservative reply for the search to plan
     * against. A single response is generated (branching 1 at min nodes) to keep depth increases cheap.
     */
    public static CombinedMove coalitionResponse(
            TerritoryGraph graph, SearchState state, UnitProfile profile, int[] side, AirReach airReach) {
        return attacksForSide(graph, state, profile, side, -1, -1, Mode.GREEDY, airReach);
    }

    private static CombinedMove attacksForSide(
            TerritoryGraph graph,
            SearchState state,
            UnitProfile profile,
            int[] side,
            int moverSideSign,
            int singlePowerIdx,
            Mode mode,
            AirReach airReach) {
        List<TacticMove> moves = new ArrayList<>();
        if (mode == Mode.PASS) {
            return new CombinedMove(moves, 0.0);
        }
        int oppSign = -moverSideSign;
        double total = 0;
        for (int t = 0; t < graph.size(); t++) {
            TacticMove chosen;
            if (graph.isWater(t)) {
                // A sea zone can host two moving-side actions: warships attacking an adjacent sea
                // zone (SEA_ATTACK) and troops already loaded on transports assaulting an adjacent
                // enemy coast (AMPHIBIOUS). Loaded land units are located in the sea zone in the
                // snapshot, so they are detectable exactly like a land stack. Take the better of the two.
                TacticMove sea = TacticMove.pass(t);
                int navalOwner = navalOwnerHere(graph, state, profile, side, moverSideSign, singlePowerIdx, t);
                if (navalOwner >= 0) {
                    int[] fleet = navalCombatUnits(graph, state, profile, t, navalOwner);
                    if (!isEmpty(fleet)) {
                        sea = bestSeaAttack(graph, state, profile, side, oppSign, navalOwner, t, fleet, mode, airReach);
                    }
                }
                TacticMove amphibious = TacticMove.pass(t);
                int troopOwner = troopOwnerHere(graph, state, profile, side, moverSideSign, singlePowerIdx, t);
                if (troopOwner >= 0) {
                    int[] troops = eligibleLandUnits(graph, state, profile, t, troopOwner);
                    if (!isEmpty(troops)) {
                        amphibious =
                                bestAmphibiousAssault(
                                        graph, state, profile, side, oppSign, troopOwner, t, troops, mode, airReach);
                    }
                }
                chosen = amphibious.scoreDelta > sea.scoreDelta ? amphibious : sea;
            } else {
                int ownerIdx = state.owner(t);
                if (ownerIdx < 0 || side[ownerIdx] != moverSideSign) {
                    continue;
                }
                if (singlePowerIdx >= 0 && ownerIdx != singlePowerIdx) {
                    continue;
                }
                int[] eligible = eligibleLandUnits(graph, state, profile, t, ownerIdx);
                if (isEmpty(eligible)) {
                    continue;
                }
                chosen =
                        bestAttackFromTerritory(
                                graph, state, profile, side, oppSign, ownerIdx, t, eligible, mode, airReach);
            }
            if (chosen.tactic != Tactic.PASS) {
                moves.add(chosen);
                total += chosen.scoreDelta;
            }
        }
        return new CombinedMove(moves, total);
    }

    private static TacticMove bestAttackFromTerritory(
            TerritoryGraph graph,
            SearchState state,
            UnitProfile profile,
            int[] side,
            int oppSign,
            int moverIdx,
            int territory,
            int[] eligible,
            Mode mode,
            AirReach airReach) {
        GamePlayer mover = graph.player(moverIdx);
        int moverSideSign = -oppSign;
        int bestTarget = -1;
        boolean bestSplit = false;
        double bestScore = mode == Mode.AGGRESSIVE ? Double.NEGATIVE_INFINITY : 0.0;
        for (int nb : graph.neighbors(territory)) {
            if (graph.isWater(nb)) {
                continue;
            }
            int nbOwner = state.owner(nb);
            if (nbOwner < 0 || side[nbOwner] != oppSign) {
                continue;
            }
            int[] defenders = unitsOwnedBySide(graph, state, side, oppSign, nb);
            boolean undefended = isEmpty(defenders);
            int[] attackers = undefended ? cheapestOne(profile, eligible) : eligible;
            BattleResult result =
                    DeterministicCombatModel.resolve(
                            graph,
                            profile,
                            mover,
                            withAir(attackers, airReach, nb, moverSideSign),
                            graph.player(nbOwner),
                            toDouble(defenders));
            double captureValue = (graph.production(nb) + graph.victoryCity(nb) * W_VICTORY_CITY) * W_CAPTURE;
            double score = result.tuvSwing * W_TUV + (result.attackerWins ? captureValue : 0.0);
            if (score > bestScore) {
                bestScore = score;
                bestTarget = nb;
                bestSplit = undefended;
            }
        }
        if (bestTarget < 0) {
            return TacticMove.pass(territory);
        }
        int[] sent = bestSplit ? cheapestOne(profile, eligible) : eligible;
        return new TacticMove(
                bestSplit ? Tactic.SPLIT_ATTACK : Tactic.ATTACK, territory, bestTarget, sent, bestScore);
    }

    /** First moving-side power (respecting singlePower) that has warships in this sea zone, or -1. */
    private static int navalOwnerHere(
            TerritoryGraph graph,
            SearchState state,
            UnitProfile profile,
            int[] side,
            int moverSideSign,
            int singlePowerIdx,
            int seaZone) {
        for (int p = 0; p < graph.playerCount(); p++) {
            if (side[p] != moverSideSign) {
                continue;
            }
            if (singlePowerIdx >= 0 && p != singlePowerIdx) {
                continue;
            }
            if (!isEmpty(navalCombatUnits(graph, state, profile, seaZone, p))) {
                return p;
            }
        }
        return -1;
    }

    /** Warships (sea units with nonzero attack or defense) owned by a player in a sea zone; excludes
     * transports and other 0-combat sea units, which cannot themselves fight. */
    private static int[] navalCombatUnits(
            TerritoryGraph graph, SearchState state, UnitProfile profile, int seaZone, int playerIdx) {
        int[] counts = new int[graph.unitTypeCount()];
        GamePlayer player = graph.player(playerIdx);
        for (int ty = 0; ty < counts.length; ty++) {
            if (!profile.isSea(ty)) {
                continue;
            }
            int n = state.unitCount(seaZone, playerIdx, ty);
            if (n <= 0) {
                continue;
            }
            var ua = graph.unitType(ty).getUnitAttachment();
            if (ua.getAttack(player) <= 0 && ua.getDefense(player) <= 0) {
                continue;
            }
            counts[ty] = n;
        }
        return counts;
    }

    /** A fleet's best adjacent sea zone to attack (the one with the largest TUV swing). Sea zones have
     * no production to capture, so the score is purely the modelled material swing. */
    private static TacticMove bestSeaAttack(
            TerritoryGraph graph,
            SearchState state,
            UnitProfile profile,
            int[] side,
            int oppSign,
            int navalOwner,
            int seaZone,
            int[] fleet,
            Mode mode,
            AirReach airReach) {
        GamePlayer mover = graph.player(navalOwner);
        int moverSideSign = -oppSign;
        int bestTarget = -1;
        double bestScore = mode == Mode.AGGRESSIVE ? Double.NEGATIVE_INFINITY : 0.0;
        for (int nb : graph.neighbors(seaZone)) {
            if (!graph.isWater(nb)) {
                continue;
            }
            int[] defenders = unitsOwnedBySide(graph, state, side, oppSign, nb);
            if (isEmpty(defenders)) {
                continue;
            }
            GamePlayer defender = repSidePlayer(graph, state, side, oppSign, nb, mover);
            BattleResult result =
                    DeterministicCombatModel.resolve(
                            graph, profile, mover, withAir(fleet, airReach, nb, moverSideSign), defender, toDouble(defenders));
            double score = result.tuvSwing * W_TUV;
            if (score > bestScore) {
                bestScore = score;
                bestTarget = nb;
            }
        }
        if (bestTarget < 0) {
            return TacticMove.pass(seaZone);
        }
        return new TacticMove(Tactic.SEA_ATTACK, seaZone, bestTarget, fleet, bestScore, navalOwner);
    }

    /** The side-{@code sign} player with the most units in a territory (for the combat model's
     * per-player defense lookup), or {@code fallback} if none. */
    private static GamePlayer repSidePlayer(
            TerritoryGraph graph, SearchState state, int[] side, int sign, int territory, GamePlayer fallback) {
        int best = -1;
        int bestCount = -1;
        for (int p = 0; p < graph.playerCount(); p++) {
            if (side[p] != sign) {
                continue;
            }
            int c = state.totalUnitCount(territory, p);
            if (c > bestCount) {
                bestCount = c;
                best = p;
            }
        }
        return best < 0 ? fallback : graph.player(best);
    }

    /** First moving-side power (respecting singlePower) with land units loaded in this sea zone, or -1.
     * Loaded troops sit in the sea zone in the snapshot, so they read like a land stack there. */
    private static int troopOwnerHere(
            TerritoryGraph graph,
            SearchState state,
            UnitProfile profile,
            int[] side,
            int moverSideSign,
            int singlePowerIdx,
            int seaZone) {
        for (int p = 0; p < graph.playerCount(); p++) {
            if (side[p] != moverSideSign) {
                continue;
            }
            if (singlePowerIdx >= 0 && p != singlePowerIdx) {
                continue;
            }
            if (!isEmpty(eligibleLandUnits(graph, state, profile, seaZone, p))) {
                return p;
            }
        }
        return -1;
    }

    /** Best adjacent enemy coast to assault from a sea zone holding loaded troops. Same scoring as a
     * land attack (material swing + captured production); {@code AMPHIBIOUS} so the materializer routes
     * the loaded units off their transports onto the coast. */
    private static TacticMove bestAmphibiousAssault(
            TerritoryGraph graph,
            SearchState state,
            UnitProfile profile,
            int[] side,
            int oppSign,
            int troopOwner,
            int seaZone,
            int[] troops,
            Mode mode,
            AirReach airReach) {
        GamePlayer mover = graph.player(troopOwner);
        int moverSideSign = -oppSign;
        int bestTarget = -1;
        double bestScore = mode == Mode.AGGRESSIVE ? Double.NEGATIVE_INFINITY : 0.0;
        for (int nb : graph.neighbors(seaZone)) {
            if (graph.isWater(nb)) {
                continue; // amphibious targets are enemy coastal land, not open sea
            }
            int nbOwner = state.owner(nb);
            if (nbOwner < 0 || side[nbOwner] != oppSign) {
                continue;
            }
            int[] defenders = unitsOwnedBySide(graph, state, side, oppSign, nb);
            BattleResult result =
                    DeterministicCombatModel.resolve(
                            graph,
                            profile,
                            mover,
                            withAir(troops, airReach, nb, moverSideSign),
                            graph.player(nbOwner),
                            toDouble(defenders));
            double captureValue = (graph.production(nb) + graph.victoryCity(nb) * W_VICTORY_CITY) * W_CAPTURE;
            double score = result.tuvSwing * W_TUV + (result.attackerWins ? captureValue : 0.0);
            if (score > bestScore) {
                bestScore = score;
                bestTarget = nb;
            }
        }
        if (bestTarget < 0) {
            return TacticMove.pass(seaZone);
        }
        return new TacticMove(Tactic.AMPHIBIOUS, seaZone, bestTarget, troops, bestScore, troopOwner);
    }

    /**
     * Builds a joint-attack variant of a baseline turn: two of the mover's territories that share a
     * common enemy neighbor pool their forces onto it when that beats attacking separately. Greedy
     * first-improvement, each territory claimed once — the paper's key combinatorial tactic.
     */
    private static CombinedMove withJointAttacks(
            TerritoryGraph graph,
            SearchState state,
            UnitProfile profile,
            int[] side,
            CombinedMove baseline,
            int moverIdx,
            AirReach airReach) {
        List<TacticMove> moves = new ArrayList<>(baseline.moves);
        double total = baseline.score;
        boolean[] claimed = new boolean[moves.size()];
        for (int i = 0; i < moves.size(); i++) {
            if (claimed[i]) {
                continue;
            }
            int srcI = moves.get(i).srcTerritory;
            int[] eligibleI = eligibleLandUnits(graph, state, profile, srcI, moverIdx);
            if (isEmpty(eligibleI)) {
                continue;
            }
            for (int j = i + 1; j < moves.size(); j++) {
                if (claimed[j]) {
                    continue;
                }
                int srcJ = moves.get(j).srcTerritory;
                int sharedTarget = sharedOppNeighbor(graph, state, side, srcI, srcJ);
                if (sharedTarget < 0) {
                    continue;
                }
                int[] eligibleJ = eligibleLandUnits(graph, state, profile, srcJ, moverIdx);
                if (isEmpty(eligibleJ)) {
                    continue;
                }
                int[] combined = sumCounts(eligibleI, eligibleJ);
                int[] defenders = unitsOwnedBySide(graph, state, side, -side[moverIdx], sharedTarget);
                BattleResult result =
                        DeterministicCombatModel.resolve(
                                graph,
                                profile,
                                graph.player(moverIdx),
                                withAir(combined, airReach, sharedTarget, side[moverIdx]),
                                graph.player(ownerOfOr(graph, state, sharedTarget, moverIdx)),
                                toDouble(defenders));
                double captureValue =
                        (graph.production(sharedTarget) + graph.victoryCity(sharedTarget) * W_VICTORY_CITY) * W_CAPTURE;
                double jointScore = result.tuvSwing * W_TUV + (result.attackerWins ? captureValue : 0.0);
                double currentSum = moves.get(i).scoreDelta + moves.get(j).scoreDelta;
                if (jointScore > currentSum) {
                    moves.set(i, new TacticMove(Tactic.ATTACK, srcI, sharedTarget, eligibleI, jointScore / 2.0));
                    moves.set(j, new TacticMove(Tactic.ATTACK, srcJ, sharedTarget, eligibleJ, jointScore / 2.0));
                    total += jointScore - currentSum;
                    claimed[i] = true;
                    claimed[j] = true;
                    break;
                }
            }
        }
        return new CombinedMove(moves, total);
    }

    private static int sharedOppNeighbor(TerritoryGraph graph, SearchState state, int[] side, int srcI, int srcJ) {
        for (int a : graph.neighbors(srcI)) {
            if (graph.isWater(a)) {
                continue;
            }
            int owner = state.owner(a);
            if (owner < 0 || side[owner] >= 0) {
                continue;
            }
            for (int b : graph.neighbors(srcJ)) {
                if (b == a) {
                    return a;
                }
            }
        }
        return -1;
    }

    private static int ownerOfOr(TerritoryGraph graph, SearchState state, int territory, int fallback) {
        int idx = state.owner(territory);
        return idx < 0 ? fallback : idx;
    }

    public static int[] unitsOwnedBySide(
            TerritoryGraph graph, SearchState state, int[] side, int sign, int territory) {
        int[] counts = new int[graph.unitTypeCount()];
        for (int p = 0; p < graph.playerCount(); p++) {
            if (side[p] != sign) {
                continue;
            }
            for (int ty = 0; ty < counts.length; ty++) {
                counts[ty] += state.unitCount(territory, p, ty);
            }
        }
        return counts;
    }

    private static int[] sumCounts(int[] a, int[] b) {
        int[] out = new int[a.length];
        for (int i = 0; i < a.length; i++) {
            out[i] = a[i] + b[i];
        }
        return out;
    }
}
