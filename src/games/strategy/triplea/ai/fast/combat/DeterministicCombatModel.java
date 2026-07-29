package games.strategy.triplea.ai.fast.combat;

import games.strategy.engine.data.GamePlayer;
import games.strategy.triplea.ai.fast.board.TerritoryGraph;
import games.strategy.triplea.attachments.UnitAttachment;

/**
 * The paper's fractional-hit-point combat resolution ("dlsAI" section V-B), extended with
 * per-unit attack/defense rolls, multi-hit-point units, and a first-strike pre-pass. Each round,
 * damage is applied as expected value ({@code power / 6}) rather than dice, and casualties are
 * removed cheapest-unit-first as fractional counts.
 *
 * <p><b>This model is strictly an internal search/evaluation tool.</b> The engine's real battle
 * resolution is a single shared component ({@code BattleDelegate}) that always uses real dice —
 * no custom AI can override it. Nothing computed here is ever reported to the engine as an
 * outcome; it only scores candidate moves before one is chosen and submitted for real.
 *
 * <p>Deliberately not modeled (approximation boundary, kept simple for M2): AA fire before combat,
 * exact {@code UnitSupportAttachment} artillery-pairing rules, multi-die choose-best mechanics,
 * and mid-battle retreat timing. First strike is approximated as a single pre-pass round applied
 * only when one side has first-strike units and the other does not (submarines vs. no destroyer,
 * roughly).
 */
public final class DeterministicCombatModel {
    private static final int MAX_ROUNDS = 4;
    private static final double EPSILON = 1e-6;

    private DeterministicCombatModel() {}

    public static BattleResult resolve(
            TerritoryGraph graph,
            UnitProfile profile,
            GamePlayer attacker,
            double[] attackerCounts,
            GamePlayer defender,
            double[] defenderCounts) {
        double[] atk = attackerCounts.clone();
        double[] def = defenderCounts.clone();
        double startAttackTuv = totalTuv(profile, atk);
        double startDefendTuv = totalTuv(profile, def);

        double attackHp = totalHp(profile, atk);
        double defendHp = totalHp(profile, def);

        // First-strike pre-pass: only meaningful when it's one-sided (e.g. submarines with no
        // destroyer present), approximating TripleA's actual first-strike rule.
        double atkFirstStrikePower = power(graph, profile, atk, attacker, true, true);
        double defFirstStrikePower = power(graph, profile, def, defender, false, true);
        if (atkFirstStrikePower > EPSILON && defFirstStrikePower <= EPSILON) {
            double dmg = atkFirstStrikePower / 6.0;
            defendHp -= dmg;
            removeCheapestFirst(profile, def, dmg);
        } else if (defFirstStrikePower > EPSILON && atkFirstStrikePower <= EPSILON) {
            double dmg = defFirstStrikePower / 6.0;
            attackHp -= dmg;
            removeCheapestFirst(profile, atk, dmg);
        }

        int round = 0;
        while (attackHp > EPSILON && defendHp > EPSILON && round < MAX_ROUNDS && hasUnits(atk) && hasUnits(def)) {
            double attackPower = power(graph, profile, atk, attacker, true, false);
            double defendPower = power(graph, profile, def, defender, false, false);
            double dmgToDefend = attackPower / 6.0;
            double dmgToAttack = defendPower / 6.0;
            defendHp -= dmgToDefend;
            attackHp -= dmgToAttack;
            removeCheapestFirst(profile, def, dmgToDefend);
            removeCheapestFirst(profile, atk, dmgToAttack);
            round++;
        }

        boolean attackerWins = defendHp <= EPSILON && attackHp > EPSILON;
        double endAttackTuv = totalTuv(profile, atk);
        double endDefendTuv = totalTuv(profile, def);
        double tuvSwing = (startDefendTuv - endDefendTuv) - (startAttackTuv - endAttackTuv);
        return new BattleResult(atk, def, attackerWins, tuvSwing);
    }

    private static double power(
            TerritoryGraph graph,
            UnitProfile profile,
            double[] counts,
            GamePlayer owner,
            boolean attacking,
            boolean firstStrikeOnly) {
        double total = 0;
        for (int i = 0; i < counts.length; i++) {
            if (counts[i] <= EPSILON) {
                continue;
            }
            if (firstStrikeOnly && !profile.isFirstStrike(i)) {
                continue;
            }
            UnitAttachment ua = graph.unitType(i).getUnitAttachment();
            int strength = attacking ? ua.getAttack(owner) : ua.getDefense(owner);
            int rolls = attacking ? ua.getAttackRolls(owner) : ua.getDefenseRolls(owner);
            total += counts[i] * strength * Math.max(1, rolls);
        }
        return total;
    }

    private static double totalHp(UnitProfile profile, double[] counts) {
        double total = 0;
        for (int i = 0; i < counts.length; i++) {
            total += counts[i] * profile.hitPoints(i);
        }
        return total;
    }

    private static double totalTuv(UnitProfile profile, double[] counts) {
        double total = 0;
        for (int i = 0; i < counts.length; i++) {
            total += counts[i] * profile.tuv(i);
        }
        return total;
    }

    private static boolean hasUnits(double[] counts) {
        for (double c : counts) {
            if (c > EPSILON) {
                return true;
            }
        }
        return false;
    }

    /** Removes {@code damage} hit-points-worth of units, cheapest unit type first, fractionally. */
    private static void removeCheapestFirst(UnitProfile profile, double[] counts, double damage) {
        double remaining = damage;
        for (int i : profile.unitTypesByTuvAscending()) {
            if (remaining <= EPSILON || counts[i] <= EPSILON) {
                continue;
            }
            int hp = profile.hitPoints(i);
            double removable = remaining / hp;
            double removed = Math.min(counts[i], removable);
            counts[i] -= removed;
            remaining -= removed * hp;
            if (remaining <= EPSILON) {
                break;
            }
        }
    }

    public static final class BattleResult {
        public final double[] attackerRemaining;
        public final double[] defenderRemaining;
        public final boolean attackerWins;
        public final double tuvSwing;

        BattleResult(double[] attackerRemaining, double[] defenderRemaining, boolean attackerWins, double tuvSwing) {
            this.attackerRemaining = attackerRemaining;
            this.defenderRemaining = defenderRemaining;
            this.attackerWins = attackerWins;
            this.tuvSwing = tuvSwing;
        }
    }
}
