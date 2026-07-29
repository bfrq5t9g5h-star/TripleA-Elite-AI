package games.strategy.triplea.ai.fast.board;

import games.strategy.engine.data.GameData;
import games.strategy.engine.data.GamePlayer;
import games.strategy.engine.data.Territory;
import games.strategy.engine.data.Unit;

/**
 * Mutable per-decision-point board abstraction: territory ownership and unit counts, rebuilt from
 * live {@link GameData} once at the start of each move/purchase call. Search mutates this in place
 * via make/unmake deltas rather than cloning it per node — real {@link Unit}/{@link Territory}
 * objects are never touched below the root of a search.
 */
public final class SearchState {
    private final TerritoryGraph graph;
    private final int[] owner; // player index, or -1 if unowned/null player
    private final int[][][] unitCount; // [territory][player][unitType]

    private SearchState(TerritoryGraph graph, int[] owner, int[][][] unitCount) {
        this.graph = graph;
        this.owner = owner;
        this.unitCount = unitCount;
    }

    public static SearchState capture(GameData data, TerritoryGraph graph) {
        try (var lock = data.acquireReadLock()) {
            int n = graph.size();
            int players = graph.playerCount();
            int types = graph.unitTypeCount();
            int[] owner = new int[n];
            int[][][] unitCount = new int[n][players][types];
            for (int i = 0; i < n; i++) {
                Territory t = graph.territory(i);
                GamePlayer o = t.getOwner();
                owner[i] = (o == null || o.isNull()) ? -1 : graph.indexOf(o);
                for (Unit u : t.getUnitCollection()) {
                    int p = graph.indexOf(u.getOwner());
                    int ty = graph.indexOf(u.getType());
                    if (p >= 0 && ty >= 0) {
                        unitCount[i][p][ty]++;
                    }
                }
            }
            return new SearchState(graph, owner, unitCount);
        }
    }

    public TerritoryGraph graph() {
        return graph;
    }

    public int owner(int territory) {
        return owner[territory];
    }

    public void setOwner(int territory, int playerIdx) {
        owner[territory] = playerIdx;
    }

    public int unitCount(int territory, int playerIdx, int unitTypeIdx) {
        return unitCount[territory][playerIdx][unitTypeIdx];
    }

    public int totalUnitCount(int territory, int playerIdx) {
        int[] byType = unitCount[territory][playerIdx];
        int sum = 0;
        for (int count : byType) {
            sum += count;
        }
        return sum;
    }

    public void addUnits(int territory, int playerIdx, int unitTypeIdx, int delta) {
        unitCount[territory][playerIdx][unitTypeIdx] += delta;
    }

    public void setUnitCount(int territory, int playerIdx, int unitTypeIdx, int value) {
        unitCount[territory][playerIdx][unitTypeIdx] = value;
    }

    /**
     * Deep copy of one territory's {@code [player][unitType]} count grid, for search make/unmake.
     * Undo is snapshot-and-restore (not arithmetic reversal), so the approximate deterministic-combat
     * results applied during a search node never have to be exactly invertible.
     */
    public int[][] snapshotCounts(int territory) {
        int[][] src = unitCount[territory];
        int[][] copy = new int[src.length][];
        for (int p = 0; p < src.length; p++) {
            copy[p] = src[p].clone();
        }
        return copy;
    }

    public void restoreCounts(int territory, int[][] snapshot) {
        int[][] dst = unitCount[territory];
        for (int p = 0; p < dst.length; p++) {
            System.arraycopy(snapshot[p], 0, dst[p], 0, dst[p].length);
        }
    }
}
