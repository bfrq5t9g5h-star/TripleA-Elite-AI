package games.strategy.triplea.ai.fast.board;

import games.strategy.engine.data.GameData;
import games.strategy.engine.data.GamePlayer;

/** Facade combining the static per-game topology cache with a fresh per-turn board snapshot. */
public final class BoardSnapshot {
    public final TerritoryGraph graph;
    public final SearchState state;
    public final GamePlayer viewer;
    public final int viewerIndex;

    private BoardSnapshot(TerritoryGraph graph, SearchState state, GamePlayer viewer, int viewerIndex) {
        this.graph = graph;
        this.state = state;
        this.viewer = viewer;
        this.viewerIndex = viewerIndex;
    }

    public static BoardSnapshot capture(GameData data, GamePlayer viewer) {
        TerritoryGraph graph = TerritoryGraph.forGame(data);
        SearchState state = SearchState.capture(data, graph);
        return new BoardSnapshot(graph, state, viewer, graph.indexOf(viewer));
    }
}
