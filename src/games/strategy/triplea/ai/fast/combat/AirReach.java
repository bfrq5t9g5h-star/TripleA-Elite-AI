package games.strategy.triplea.ai.fast.combat;

import games.strategy.engine.data.GamePlayer;
import games.strategy.triplea.ai.fast.board.SearchState;
import games.strategy.triplea.ai.fast.board.TerritoryGraph;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;

/**
 * Precomputed "which of our air can strike here" table for the combat search, so the tactical
 * generator and {@link games.strategy.triplea.ai.fast.search.MoveApplier} can fold reachable friendly
 * air into a battle's attacker pool. This is what lets the search <i>choose</i> targets that only
 * become profitable once air support is counted — without it, air was purely a post-hoc reinforcement
 * layer that never changed which land/sea targets the search picked.
 *
 * <p>Computed once at the root of a combat search and reused at every node: air units are never moved
 * by the int-count search (only land/sea attacks mutate {@link SearchState}), so air positions — and
 * therefore reachability — are constant for the whole phase. Reach is approximated as BFS hop-distance
 * over the territory graph up to a unit's movement (air flies over land and sea alike); this slightly
 * over-reaches on maps where a step costs more than one movement, which only ever makes the search
 * value air support a touch optimistically. It is deliberately a per-<i>side</i> table (all +1 air
 * pooled, all −1 air pooled) rather than per-power, so on the viewer's own ply it may count an ally's
 * reachable air as joining — a bounded over-count accepted for target selection, since the actual
 * plane-by-plane assignment (one plane, one target, with landing) is done for real by
 * {@code AirCombatPlanner}.
 */
public final class AirReach {
    private final int[][][] byTargetSide; // [0 = +side, 1 = -side][territory][unitType]

    private AirReach(int[][][] byTargetSide) {
        this.byTargetSide = byTargetSide;
    }

    public static AirReach compute(TerritoryGraph graph, SearchState state, UnitProfile profile, int[] side) {
        int n = graph.size();
        int types = graph.unitTypeCount();
        int players = graph.playerCount();
        int[][][] reach = new int[2][n][types];
        boolean[] isAirType = new boolean[types];
        for (int ty = 0; ty < types; ty++) {
            isAirType[ty] = profile.isAir(ty);
        }
        for (int p = 0; p < players; p++) {
            if (side[p] == 0) {
                continue;
            }
            int sel = side[p] > 0 ? 0 : 1;
            GamePlayer gp = graph.player(p);
            for (int o = 0; o < n; o++) {
                for (int ty = 0; ty < types; ty++) {
                    if (!isAirType[ty]) {
                        continue;
                    }
                    int c = state.unitCount(o, p, ty);
                    if (c <= 0) {
                        continue;
                    }
                    int mv = graph.unitType(ty).getUnitAttachment().getMovement(gp);
                    if (mv <= 0) {
                        continue;
                    }
                    spread(graph, reach[sel], o, mv, ty, c);
                }
            }
        }
        return new AirReach(reach);
    }

    /** Adds {@code c} of unit type {@code ty} to every territory within {@code maxHops} of {@code origin}. */
    private static void spread(TerritoryGraph graph, int[][] reachSel, int origin, int maxHops, int ty, int c) {
        int n = graph.size();
        int[] dist = new int[n];
        Arrays.fill(dist, -1);
        Deque<Integer> queue = new ArrayDeque<>();
        dist[origin] = 0;
        queue.add(origin);
        while (!queue.isEmpty()) {
            int cur = queue.poll();
            if (cur != origin) {
                reachSel[cur][ty] += c; // air can strike here but is never based here for scoring
            }
            if (dist[cur] >= maxHops) {
                continue;
            }
            for (int nb : graph.neighbors(cur)) {
                if (dist[nb] >= 0) {
                    continue;
                }
                dist[nb] = dist[cur] + 1;
                queue.add(nb);
            }
        }
    }

    /**
     * Air counts (by unit type) belonging to the {@code moverSideSign} side that can strike
     * {@code territory}. Never null; a zero vector when no air reaches. The returned array is shared —
     * treat it as read-only.
     */
    public int[] support(int territory, int moverSideSign) {
        return byTargetSide[moverSideSign > 0 ? 0 : 1][territory];
    }
}
