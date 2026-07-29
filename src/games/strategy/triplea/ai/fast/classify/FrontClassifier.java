package games.strategy.triplea.ai.fast.classify;

import games.strategy.engine.data.GameData;
import games.strategy.engine.data.GamePlayer;
import games.strategy.engine.data.RelationshipTracker;
import games.strategy.triplea.ai.fast.board.BoardSnapshot;
import games.strategy.triplea.ai.fast.board.SearchState;
import games.strategy.triplea.ai.fast.board.TerritoryGraph;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.EnumSet;

/**
 * Computes front-line/reinforcement/supply territory roles fresh from the live board every turn —
 * replaces the paper's hardcoded-per-map classification, since on the full map fronts move as the
 * war progresses. FRONT_SEA is a deliberately coarse placeholder here (refined in M3 alongside the
 * naval tactic generator); AMPHIBIOUS_LANE is not computed yet (M3).
 */
public final class FrontClassifier {
    private static final int SUPPLY_BFS_RADIUS = 8;

    private FrontClassifier() {}

    @SuppressWarnings("unchecked")
    public static EnumSet<TerritoryRole>[] classify(GameData data, BoardSnapshot snapshot) {
        TerritoryGraph graph = snapshot.graph;
        SearchState state = snapshot.state;
        int n = graph.size();
        EnumSet<TerritoryRole>[] roles = new EnumSet[n];
        for (int i = 0; i < n; i++) {
            roles[i] = EnumSet.noneOf(TerritoryRole.class);
        }

        RelationshipTracker rel = data.getRelationshipTracker();
        GamePlayer viewer = snapshot.viewer;

        for (int i = 0; i < n; i++) {
            if (!isOursOrAllied(state, graph, rel, viewer, i)) {
                continue;
            }
            if (graph.isWater(i)) {
                classifyFrontSea(snapshot, rel, viewer, i, roles);
                continue;
            }
            for (int nb : graph.neighbors(i)) {
                if (graph.isWater(nb)) {
                    continue;
                }
                GamePlayer nbOwner = ownerOf(graph, state, nb);
                if (nbOwner != null && rel.isAtWar(viewer, nbOwner)) {
                    roles[i].add(TerritoryRole.FRONT_LAND);
                    break;
                }
            }
            if (state.owner(i) == snapshot.viewerIndex && hasProducerUnit(state, graph, snapshot.viewerIndex, i)) {
                roles[i].add(TerritoryRole.REINFORCEMENT);
            }
        }

        tagSupply(snapshot, rel, viewer, roles);
        return roles;
    }

    private static void tagSupply(
            BoardSnapshot snapshot, RelationshipTracker rel, GamePlayer viewer, EnumSet<TerritoryRole>[] roles) {
        TerritoryGraph graph = snapshot.graph;
        SearchState state = snapshot.state;
        int n = graph.size();
        boolean[] visited = new boolean[n];
        Deque<int[]> frontier = new ArrayDeque<>(); // {territoryIdx, distance}
        for (int i = 0; i < n; i++) {
            if (roles[i].contains(TerritoryRole.FRONT_LAND)) {
                frontier.add(new int[] {i, 0});
                visited[i] = true;
            }
        }
        while (!frontier.isEmpty()) {
            int[] cur = frontier.poll();
            int t = cur[0];
            int dist = cur[1];
            if (dist >= SUPPLY_BFS_RADIUS) {
                continue;
            }
            for (int nb : graph.neighbors(t)) {
                if (visited[nb] || graph.isWater(nb) || !isOursOrAllied(state, graph, rel, viewer, nb)) {
                    continue;
                }
                visited[nb] = true;
                if (!roles[nb].contains(TerritoryRole.FRONT_LAND)
                        && !roles[nb].contains(TerritoryRole.REINFORCEMENT)
                        && state.owner(nb) == snapshot.viewerIndex
                        && state.totalUnitCount(nb, snapshot.viewerIndex) > 0) {
                    roles[nb].add(TerritoryRole.SUPPLY);
                }
                frontier.add(new int[] {nb, dist + 1});
            }
        }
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

    private static boolean hasProducerUnit(SearchState state, TerritoryGraph graph, int playerIdx, int territory) {
        for (int ty = 0; ty < graph.unitTypeCount(); ty++) {
            if (graph.canProduceUnits(ty) && state.unitCount(territory, playerIdx, ty) > 0) {
                return true;
            }
        }
        return false;
    }

    private static void classifyFrontSea(
            BoardSnapshot snapshot,
            RelationshipTracker rel,
            GamePlayer viewer,
            int territory,
            EnumSet<TerritoryRole>[] roles) {
        TerritoryGraph graph = snapshot.graph;
        SearchState state = snapshot.state;
        if (state.totalUnitCount(territory, snapshot.viewerIndex) <= 0) {
            return;
        }
        for (int nb : graph.neighbors(territory)) {
            GamePlayer nbOwner = ownerOf(graph, state, nb);
            boolean enemyOwned = nbOwner != null && rel.isAtWar(viewer, nbOwner);
            if (enemyOwned || hasEnemyUnits(state, graph, rel, viewer, nb)) {
                roles[territory].add(TerritoryRole.FRONT_SEA);
                return;
            }
        }
    }

    private static boolean hasEnemyUnits(
            SearchState state, TerritoryGraph graph, RelationshipTracker rel, GamePlayer viewer, int territory) {
        for (int p = 0; p < graph.playerCount(); p++) {
            GamePlayer owner = graph.player(p);
            if (!owner.equals(viewer) && rel.isAtWar(viewer, owner) && state.totalUnitCount(territory, p) > 0) {
                return true;
            }
        }
        return false;
    }
}
