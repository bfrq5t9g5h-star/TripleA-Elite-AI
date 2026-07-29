package games.strategy.triplea.ai.fast.tactics;

/**
 * One instantiated tactic: a tactic type, the territory it applies to, a destination (attack
 * target / retreat-to / reinforce-toward territory — -1 when not applicable, e.g. PASS), the
 * unit-type counts (indexed by unit-type index) committed to it, and {@code actor} — the player
 * index that owns those units.
 *
 * <p>{@code actor} matters for naval tactics: sea zones are unowned ({@code owner == -1}), so the
 * committed units' owner cannot be derived from the source territory the way it can for a land
 * attack. {@code actor == -1} means "derive the owner from the source territory's owner" (land
 * attacks); a non-negative {@code actor} names the owning player explicitly (sea attacks).
 *
 * <p>{@code via} is the full ordered territory-index route a {@code LOAD_AND_SAIL} follows —
 * {@code [landSource, transportSeaZone, ...intermediate sea zones..., stagingSeaZone]} — since a
 * transport load-and-sail is inherently multi-step (board at the coast, then ferry across several
 * sea zones) and cannot be reconstructed from a single src/dst pair. It is {@code null} for the
 * single-hop tactics, whose materializer builds {@code new Route(src, dst)} directly.
 */
public final class TacticMove {
    public final Tactic tactic;
    public final int srcTerritory;
    public final int dstTerritory;
    public final int[] unitCounts;
    public final double scoreDelta;
    public final int actor;
    public final int[] via;

    public TacticMove(Tactic tactic, int srcTerritory, int dstTerritory, int[] unitCounts, double scoreDelta) {
        this(tactic, srcTerritory, dstTerritory, unitCounts, scoreDelta, -1, null);
    }

    public TacticMove(
            Tactic tactic, int srcTerritory, int dstTerritory, int[] unitCounts, double scoreDelta, int actor) {
        this(tactic, srcTerritory, dstTerritory, unitCounts, scoreDelta, actor, null);
    }

    public TacticMove(
            Tactic tactic,
            int srcTerritory,
            int dstTerritory,
            int[] unitCounts,
            double scoreDelta,
            int actor,
            int[] via) {
        this.tactic = tactic;
        this.srcTerritory = srcTerritory;
        this.dstTerritory = dstTerritory;
        this.unitCounts = unitCounts;
        this.scoreDelta = scoreDelta;
        this.actor = actor;
        this.via = via;
    }

    public static TacticMove pass(int territory) {
        return new TacticMove(Tactic.PASS, territory, -1, null, 0.0);
    }

    /**
     * A load-and-sail: {@code landSource} holds the troops, {@code stagingSeaZone} is where the
     * loaded transports end up (adjacent to the target enemy coast), and {@code route} is the full
     * ordered path {@code [landSource, transportSeaZone, ..., stagingSeaZone]}.
     */
    public static TacticMove loadAndSail(
            int landSource, int stagingSeaZone, int[] troopCounts, double scoreDelta, int actor, int[] route) {
        return new TacticMove(Tactic.LOAD_AND_SAIL, landSource, stagingSeaZone, troopCounts, scoreDelta, actor, route);
    }
}
