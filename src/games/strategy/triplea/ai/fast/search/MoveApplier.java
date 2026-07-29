package games.strategy.triplea.ai.fast.search;

import games.strategy.engine.data.GamePlayer;
import games.strategy.triplea.ai.fast.board.SearchState;
import games.strategy.triplea.ai.fast.board.TerritoryGraph;
import games.strategy.triplea.ai.fast.combat.AirReach;
import games.strategy.triplea.ai.fast.combat.DeterministicCombatModel;
import games.strategy.triplea.ai.fast.combat.DeterministicCombatModel.BattleResult;
import games.strategy.triplea.ai.fast.combat.UnitProfile;
import games.strategy.triplea.ai.fast.tactics.CombinedMove;
import games.strategy.triplea.ai.fast.tactics.Tactic;
import games.strategy.triplea.ai.fast.tactics.TacticMove;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Applies a {@link CombinedMove}'s attacks to a {@link SearchState} in place (resolving each battle
 * with the internal {@link DeterministicCombatModel}) and returns an {@link Undo} that restores the
 * exact prior state. This is the make/unmake the negamax search recurses on — no {@code GameData}
 * cloning, and undo is snapshot-restore of the touched territories, so the combat model's fractional
 * results never need to be arithmetically invertible.
 *
 * <p>Only {@code ATTACK}/{@code SPLIT_ATTACK} tactics mutate state here (the only tactics the combat
 * search branches over); {@code PASS} and the noncombat reinforce/retreat tactics are no-ops for the
 * search's purposes. Attacks are pooled per destination first, so a joint attack from two source
 * territories onto one target resolves as a single battle — matching how the real engine merges
 * same-target attacks in one combat-move phase.
 *
 * <p>Approximation boundary (documented deliberately): on a win the surviving attackers occupy the
 * target and the defenders are removed; on a loss the attackers retreat (survivors returned to the
 * largest-contributing source) and the defenders are reduced to their survivors. Fractional survivor
 * counts are rounded to ints. These only need to be good enough to rank candidate moves.
 */
public final class MoveApplier {
    private MoveApplier() {}

    public static Undo apply(
            SearchState state, TerritoryGraph graph, UnitProfile profile, CombinedMove move, int[] side, AirReach airReach) {
        Undo undo = new Undo();
        int types = graph.unitTypeCount();

        // Pool attackers by destination; remove sent units from their sources up front. A single
        // Battle per destination holds the pooled attackers, the representative attacking power, and
        // its source — set on the first contribution so it is never absent when we resolve.
        Map<Integer, Battle> battles = new HashMap<>();
        for (TacticMove tm : move.moves) {
            if (!isAttack(tm.tactic) || tm.unitCounts == null || tm.dstTerritory < 0) {
                continue;
            }
            int src = tm.srcTerritory;
            int dst = tm.dstTerritory;
            // Naval/amphibious tactics carry their owning player explicitly, since the source sea zone
            // is unowned; land attacks derive it from the source territory's owner.
            int ownerIdx = tm.actor >= 0 ? tm.actor : state.owner(src);
            if (ownerIdx < 0) {
                continue;
            }
            undo.save(state, src);
            for (int ty = 0; ty < types; ty++) {
                int want = tm.unitCounts[ty];
                if (want > 0) {
                    int have = state.unitCount(src, ownerIdx, ty);
                    state.addUnits(src, ownerIdx, ty, -Math.min(want, have));
                }
            }
            Battle battle = battles.get(dst);
            if (battle == null) {
                battle = new Battle(types, ownerIdx, src);
                battles.put(dst, battle);
            }
            double tuvSum = 0;
            for (int ty = 0; ty < types; ty++) {
                battle.attackers[ty] += tm.unitCounts[ty];
                tuvSum += tm.unitCounts[ty] * (double) profile.tuv(ty);
            }
            // The largest-TUV contributor represents the pooled stack (owner + retreat source).
            if (tuvSum > battle.bestTuv) {
                battle.bestTuv = tuvSum;
                battle.moverIdx = ownerIdx;
                battle.src = src;
            }
        }

        // Resolve one battle per destination.
        for (Map.Entry<Integer, Battle> e : battles.entrySet()) {
            int dst = e.getKey();
            Battle battle = e.getValue();
            int[] attackers = battle.attackers;
            int moverIdx = battle.moverIdx;
            int moverSide = side[moverIdx];
            int oppSign = -moverSide;
            undo.save(state, dst);

            int[] defenders = new int[types];
            int repDef = -1;
            int repDefCount = -1;
            for (int p = 0; p < graph.playerCount(); p++) {
                if (moverSide == 0 || side[p] != oppSign) {
                    continue;
                }
                int total = 0;
                for (int ty = 0; ty < types; ty++) {
                    int c = state.unitCount(dst, p, ty);
                    defenders[ty] += c;
                    total += c;
                }
                if (total > repDefCount) {
                    repDefCount = total;
                    repDef = p;
                }
            }

            GamePlayer atkPlayer = graph.player(moverIdx);
            GamePlayer defPlayer = repDef >= 0 ? graph.player(repDef) : atkPlayer;
            // Fold in reachable friendly air as virtual attackers: they fight (softening/killing the
            // defender and possibly turning a loss into a win) but are never removed from their origin
            // or placed at the target — air flies home for real in AirCombatPlanner/AirLandingPlanner.
            double[] atk = toDouble(attackers);
            if (airReach != null && moverSide != 0) {
                int[] air = airReach.support(dst, moverSide);
                for (int ty = 0; ty < types; ty++) {
                    atk[ty] += air[ty];
                }
            }
            BattleResult result =
                    DeterministicCombatModel.resolve(
                            graph, profile, atkPlayer, atk, defPlayer, toDouble(defenders));

            // Clear all opposing-side units on the target regardless of outcome, then rebuild.
            for (int p = 0; p < graph.playerCount(); p++) {
                if (moverSide != 0 && side[p] == oppSign) {
                    for (int ty = 0; ty < types; ty++) {
                        state.setUnitCount(dst, p, ty, 0);
                    }
                }
            }
            if (result.attackerWins) {
                if (!graph.isWater(dst)) {
                    state.setOwner(dst, moverIdx); // water sea zones stay unowned
                }
                addRoundedGroundOnly(state, dst, moverIdx, result.attackerRemaining, profile);
            } else {
                if (repDef >= 0) {
                    addRounded(state, dst, repDef, result.defenderRemaining);
                }
                addRoundedGroundOnly(state, battle.src, moverIdx, result.attackerRemaining, profile);
            }
        }
        return undo;
    }

    /** Restores the state to exactly what it was before the matching {@link #apply} call. */
    public static void revert(SearchState state, Undo undo) {
        undo.restore(state);
    }

    /** The tactics resolved as a battle (attackers vs. defenders at a destination). */
    private static boolean isAttack(Tactic tactic) {
        return tactic == Tactic.ATTACK
                || tactic == Tactic.SPLIT_ATTACK
                || tactic == Tactic.SEA_ATTACK
                || tactic == Tactic.AMPHIBIOUS;
    }

    /** Pooled attackers heading for one destination, plus the representative attacking power/source. */
    private static final class Battle {
        final int[] attackers;
        int moverIdx;
        int src;
        double bestTuv = -1.0;

        Battle(int types, int moverIdx, int src) {
            this.attackers = new int[types];
            this.moverIdx = moverIdx;
            this.src = src;
        }
    }

    private static void addRounded(SearchState state, int territory, int playerIdx, double[] counts) {
        for (int ty = 0; ty < counts.length; ty++) {
            int v = (int) Math.round(counts[ty]);
            if (v > 0) {
                state.addUnits(territory, playerIdx, ty, v);
            }
        }
    }

    /**
     * Like {@link #addRounded} but skips air unit types — used for attacker survivors, whose air was a
     * virtual (reachable) contributor to the battle and lives at its own origin, not at the target or
     * retreat territory.
     */
    private static void addRoundedGroundOnly(
            SearchState state, int territory, int playerIdx, double[] counts, UnitProfile profile) {
        for (int ty = 0; ty < counts.length; ty++) {
            if (profile.isAir(ty)) {
                continue;
            }
            int v = (int) Math.round(counts[ty]);
            if (v > 0) {
                state.addUnits(territory, playerIdx, ty, v);
            }
        }
    }

    private static double[] toDouble(int[] counts) {
        double[] out = new double[counts.length];
        for (int i = 0; i < counts.length; i++) {
            out[i] = counts[i];
        }
        return out;
    }

    /** Records touched territories' prior owner/counts so a search node can be undone exactly. */
    public static final class Undo {
        private final BitSet saved = new BitSet();
        private final List<Integer> territories = new ArrayList<>();
        private final List<Integer> owners = new ArrayList<>();
        private final List<int[][]> counts = new ArrayList<>();

        void save(SearchState state, int t) {
            if (saved.get(t)) {
                return;
            }
            saved.set(t);
            territories.add(t);
            owners.add(state.owner(t));
            counts.add(state.snapshotCounts(t));
        }

        void restore(SearchState state) {
            for (int i = territories.size() - 1; i >= 0; i--) {
                int t = territories.get(i);
                state.setOwner(t, owners.get(i));
                state.restoreCounts(t, counts.get(i));
            }
        }
    }
}
