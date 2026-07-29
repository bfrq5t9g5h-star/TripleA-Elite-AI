package games.strategy.triplea.ai.fast.search;

import games.strategy.triplea.ai.fast.tactics.CombinedMove;

public final class SearchResult {
    public final CombinedMove bestCombinedMove;
    public final int depthReached;
    public final int nodesVisited;
    public final double score;

    public SearchResult(CombinedMove bestCombinedMove, int depthReached, int nodesVisited, double score) {
        this.bestCombinedMove = bestCombinedMove;
        this.depthReached = depthReached;
        this.nodesVisited = nodesVisited;
        this.score = score;
    }
}
