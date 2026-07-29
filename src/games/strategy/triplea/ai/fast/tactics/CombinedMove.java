package games.strategy.triplea.ai.fast.tactics;

import java.util.List;

/** A full phase's worth of {@link TacticMove}s (one per relevant territory) plus their total score. */
public final class CombinedMove {
    public final List<TacticMove> moves;
    public final double score;

    public CombinedMove(List<TacticMove> moves, double score) {
        this.moves = moves;
        this.score = score;
    }
}
