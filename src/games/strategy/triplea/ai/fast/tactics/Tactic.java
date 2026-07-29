package games.strategy.triplea.ai.fast.tactics;

/**
 * The paper's four atomic land tactics (ATTACK, RETREAT, SPLIT_ATTACK, PASS), the reinforcement
 * choices for REINFORCEMENT territories, and the naval/amphibious extensions for the full map.
 * M2 generates ATTACK/SPLIT_ATTACK/PASS (combat-move phase) and RETREAT/REINFORCE_ONE/PASS
 * (noncombat-move phase); SEA_ATTACK/AMPHIBIOUS/REINFORCE_SPLIT are reserved for M3.
 *
 * <p>{@code LOAD_AND_SAIL} is the noncombat tactic that makes {@code AMPHIBIOUS} fire: it loads
 * coastal troops onto adjacent transports and sails them to a sea zone next to an enemy coast, so
 * the following turn's combat-move {@code AMPHIBIOUS} generator has staged troops to assault with.
 */
public enum Tactic {
    ATTACK,
    RETREAT,
    SPLIT_ATTACK,
    PASS,
    SEA_ATTACK,
    AMPHIBIOUS,
    LOAD_AND_SAIL,
    REINFORCE_ONE,
    REINFORCE_SPLIT,
    REINFORCE_HOLD
}
