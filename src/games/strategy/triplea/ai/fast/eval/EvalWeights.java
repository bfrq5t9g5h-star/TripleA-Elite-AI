package games.strategy.triplea.ai.fast.eval;

/**
 * Immutable snapshot of one power's learned play weights for a single turn — the coefficients the
 * (1+1)-ES in {@code ClaudeBrain} tunes across self-play games. Produced by
 * {@code ClaudeBrain.evalWeights(power)} once per decision and threaded read-only into the search
 * ({@link PositionEvaluator}, the negamax accept threshold) and the purchase planner.
 *
 * <p><b>These do NOT define fitness.</b> The end-of-game fitness ({@code ClaudeScore}) keeps fixed
 * board-control shares; these weights only shape <i>how the AI plays</i> toward that fixed objective,
 * so the ES cannot raise its own score by reshaping the yardstick. See the milestone notes.
 *
 * <p>Every field is already {@code base + delta} clamped to its legal range by {@code ClaudeBrain};
 * consumers use them directly.
 */
public final class EvalWeights {
    /** Multiplier on summed unit TUV in the search leaf eval (was the fixed 1.0 MATERIAL_WEIGHT). */
    public final double materialWeight;
    /** Multiplier on owned-territory production in the leaf eval (was the fixed 1.0 TERRITORY_WEIGHT). */
    public final double productionWeight;
    /** Multiplier on owned victory cities in the leaf eval (was the fixed 3.0 VICTORY_CITY_WEIGHT). */
    public final double victoryCityWeight;
    /** Flat leaf-eval bonus per owned territory that holds a unit able to produce units (a factory). */
    public final double placementCapacity;
    /** Flat leaf-eval bonus per own non-infrastructure unit sitting adjacent to an enemy-owned territory. */
    public final double frontPressure;
    /** Bias tilting the land purchase budget toward attack-strong (>1) vs defense-strong (<1) units. */
    public final double offenseBias;
    /**
     * Root-only combat willingness: added to the value of any move that actually acts, so a small
     * positive value makes the AI accept marginally-negative attacks (pressure/trades) and a negative
     * value makes it hold. {@code 0} reproduces pure max-value selection.
     */
    public final double aggressionBias;

    private final double reserveEarly;
    private final double reserveMid;
    private final double reserveLate;

    public EvalWeights(
            double materialWeight,
            double productionWeight,
            double victoryCityWeight,
            double placementCapacity,
            double frontPressure,
            double reserveEarly,
            double reserveMid,
            double reserveLate,
            double offenseBias,
            double aggressionBias) {
        this.materialWeight = materialWeight;
        this.productionWeight = productionWeight;
        this.victoryCityWeight = victoryCityWeight;
        this.placementCapacity = placementCapacity;
        this.frontPressure = frontPressure;
        this.reserveEarly = reserveEarly;
        this.reserveMid = reserveMid;
        this.reserveLate = reserveLate;
        this.offenseBias = offenseBias;
        this.aggressionBias = aggressionBias;
    }

    /**
     * Fraction of a turn's PUs to withhold from purchasing (banked; the delegate carries it over),
     * selected by game phase using the same round thresholds as {@code ClaudeBrain.phase}: early
     * ({@code round<=3}), mid ({@code round<=8}), late.
     */
    public double reserveFraction(int round) {
        if (round <= 3) {
            return reserveEarly;
        }
        return round <= 8 ? reserveMid : reserveLate;
    }

    /** Default (unlearned) weights: reproduces the pre-M5 fixed eval plus inert purchase knobs. */
    public static EvalWeights defaults() {
        return new EvalWeights(1.0, 1.0, 3.0, 2.0, 0.3, 0.0, 0.0, 0.0, 1.0, 0.0);
    }
}
