package games.strategy.triplea.ai.fast.purchase;

import games.strategy.engine.data.GameData;
import games.strategy.engine.data.GamePlayer;
import games.strategy.engine.data.NamedAttachable;
import games.strategy.engine.data.ProductionFrontier;
import games.strategy.engine.data.ProductionRule;
import games.strategy.engine.data.Resource;
import games.strategy.engine.data.UnitType;
import games.strategy.triplea.Constants;
import games.strategy.triplea.ai.fast.board.SearchState;
import games.strategy.triplea.ai.fast.board.TerritoryGraph;
import games.strategy.triplea.ai.fast.combat.UnitProfile;
import games.strategy.triplea.ai.fast.eval.EvalWeights;
import games.strategy.triplea.attachments.UnitAttachment;

import java.util.ArrayList;
import java.util.List;
import org.triplea.java.collections.IntegerMap;

/**
 * M4 placeholder purchase planner — deliberately naive, NOT the real design (see the project plan:
 * real purchase planning, with multi-turn buildup and navy-for-power-projection, is a separate
 * follow-up effort). Its only job is to spend PUs on sane land-combat units so training games don't
 * waste money while the tactical search/combat/eval core is being validated.
 *
 * <p>Strategy: restrict to production rules whose every result is a land <i>or air</i> combat unit
 * (still excludes sea, transports, factories, and other infrastructure — sea placement needs adjacent
 * water and is a later pass). A bounded share of the budget ({@link #AIR_BUDGET_SHARE}) is spent on
 * air first — fighters/tactical/strategic bombers the {@code AirCombatPlanner} now flies into combat
 * and lands each turn — then the rest (plus any air leftover) goes to land, round-robin one of each
 * affordable rule per pass, cheapest first, until nothing affordable remains. Round-robin yields a
 * non-degenerate mix (infantry/artillery/armor/fighter/…) that naturally skews cheaper as the budget
 * shrinks. Buys nothing if the player has no factory to place at, so PUs aren't converted into units
 * that would sit unplaced and be lost.
 */
public final class PurchasePlanner {
    /** Fraction of the turn's PUs reserved for air; the remainder (and any unspent air budget) is land. */
    private static final double AIR_BUDGET_SHARE = 0.30;

    /** A chosen purchase: the rule multiset to submit plus a summary for logging. */
    public static final class Plan {
        public final IntegerMap<ProductionRule> rules;
        public final int spent;
        public final int itemCount;
        public final int airCount;

        Plan(IntegerMap<ProductionRule> rules, int spent, int itemCount, int airCount) {
            this.rules = rules;
            this.spent = spent;
            this.itemCount = itemCount;
            this.airCount = airCount;
        }
    }

    private static final Plan EMPTY = new Plan(new IntegerMap<>(), 0, 0, 0);

    public Plan plan(
            GameData data,
            GamePlayer player,
            TerritoryGraph graph,
            SearchState state,
            int pus,
            int round,
            EvalWeights weights) {
        if (pus <= 0) {
            return EMPTY;
        }
        try (var lock = data.acquireReadLock()) {
            ProductionFrontier frontier = player.getProductionFrontier();
            if (frontier == null) {
                return EMPTY;
            }
            Resource pu = data.getResourceList().getResourceOptional(Constants.PUS).orElse(null);
            if (pu == null) {
                return EMPTY;
            }
            if (!hasPlacementSite(state, graph, player)) {
                return EMPTY; // nowhere to place land units -> don't burn PUs on unplaceable units
            }

            UnitProfile profile = UnitProfile.forGame(data, graph);
            List<Candidate> landCandidates = new ArrayList<>();
            List<Candidate> airCandidates = new ArrayList<>();
            for (ProductionRule rule : frontier.getRules()) {
                int cost = rule.getCosts().getInt(pu);
                if (cost <= 0 || cost > pus) {
                    continue; // free/non-PU rules and anything we can never afford this turn
                }
                if (isCombatRule(rule, graph, profile, false)) {
                    landCandidates.add(new Candidate(rule, cost, isOffenseRule(rule, player)));
                } else if (isCombatRule(rule, graph, profile, true)) {
                    airCandidates.add(new Candidate(rule, cost, true));
                }
            }
            if (landCandidates.isEmpty() && airCandidates.isEmpty()) {
                return EMPTY;
            }
            landCandidates.sort((a, b) -> Integer.compare(a.cost, b.cost));
            airCandidates.sort((a, b) -> Integer.compare(a.cost, b.cost));

            // Reserve a learned, phase-dependent fraction of the turn's PUs (the delegate banks the
            // unspent remainder for a future turn); default 0 spends everything as before.
            double reserveFrac = clamp(weights.reserveFraction(round), 0.0, 0.6);
            int spendable = Math.max(0, pus - (int) Math.floor(pus * reserveFrac));

            IntegerMap<ProductionRule> buy = new IntegerMap<>();
            int[] tally = new int[2]; // {spent, items}
            int remaining = spendable;
            // Air first, capped at its budget share, so a land backbone is always still affordable.
            // If the share can't afford even the cheapest plane but the economy comfortably could,
            // round the air budget up to one plane so mid-income powers still build some air.
            int airBudget = 0;
            if (!airCandidates.isEmpty()) {
                int cheapestAir = airCandidates.get(0).cost;
                airBudget = (int) Math.floor(spendable * AIR_BUDGET_SHARE);
                if (airBudget < cheapestAir && spendable >= 2 * cheapestAir) {
                    airBudget = cheapestAir;
                }
            }
            remaining -= roundRobin(airCandidates, buy, Math.min(airBudget, remaining), tally);

            // Land, split between attack-strong and defense-strong units by the learned offense bias
            // (offenseBias=1 -> a 50/50 split; higher favors offense). The mop-up passes below reclaim
            // any share a sub-list couldn't spend, so no PUs are stranded regardless of the split.
            List<Candidate> offenseLand = new ArrayList<>();
            List<Candidate> defenseLand = new ArrayList<>();
            for (Candidate c : landCandidates) {
                (c.offense ? offenseLand : defenseLand).add(c);
            }
            double offenseShare = clamp(weights.offenseBias / (weights.offenseBias + 1.0), 0.2, 0.8);
            int landBudget = remaining;
            int offenseBudget = (int) Math.floor(landBudget * offenseShare);
            remaining -= roundRobin(offenseLand, buy, Math.min(offenseBudget, remaining), tally);
            remaining -= roundRobin(defenseLand, buy, remaining, tally);
            // Mop up over all land, then over everything, so leftover PUs aren't stranded.
            remaining -= roundRobin(landCandidates, buy, remaining, tally);
            List<Candidate> all = new ArrayList<>(landCandidates);
            all.addAll(airCandidates);
            all.sort((a, b) -> Integer.compare(a.cost, b.cost));
            remaining -= roundRobin(all, buy, remaining, tally);

            if (buy.isEmpty()) {
                return EMPTY;
            }
            int airCount = 0;
            for (ProductionRule rule : buy.keySet()) {
                if (isCombatRule(rule, graph, profile, true)) {
                    airCount += buy.getInt(rule);
                }
            }
            return new Plan(buy, tally[0], tally[1], airCount);
        }
    }

    private static double clamp(double v, double lo, double hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    /**
     * True if a rule's units are attack-leaning (summed attack &ge; summed defense across its results,
     * for this player's current tech). Infantry come out defensive; artillery/armor offensive.
     */
    private static boolean isOffenseRule(ProductionRule rule, GamePlayer player) {
        IntegerMap<NamedAttachable> results = rule.getResults();
        int attack = 0;
        int defense = 0;
        for (NamedAttachable result : results.keySet()) {
            if (!(result instanceof UnitType unitType)) {
                continue;
            }
            UnitAttachment ua = unitType.getUnitAttachment();
            int count = results.getInt(result);
            attack += ua.getAttack(player) * count;
            defense += ua.getDefense(player) * count;
        }
        return attack >= defense;
    }

    /**
     * Round-robin buys one of each affordable candidate per pass, cheapest first, until nothing fits
     * within {@code budget}. Accumulates spend/item counts into {@code tally} ({spent, items}) and
     * returns the PUs spent by this call.
     */
    private static int roundRobin(
            List<Candidate> candidates, IntegerMap<ProductionRule> buy, int budget, int[] tally) {
        int remaining = budget;
        int spent = 0;
        boolean boughtThisPass = true;
        while (boughtThisPass) {
            boughtThisPass = false;
            for (Candidate c : candidates) {
                if (c.cost <= remaining) {
                    buy.add(c.rule, 1);
                    remaining -= c.cost;
                    spent += c.cost;
                    tally[0] += c.cost;
                    tally[1]++;
                    boughtThisPass = true;
                }
            }
        }
        return spent;
    }

    /**
     * True once every result of {@code rule} is a placeable combat unit of the requested kind — air
     * ({@code air == true}: fighter/tactical/strategic bomber) or land ({@code air == false}:
     * infantry/artillery/armor/…). Mixed or infrastructure/sea rules match neither.
     */
    private static boolean isCombatRule(
            ProductionRule rule, TerritoryGraph graph, UnitProfile profile, boolean air) {
        IntegerMap<NamedAttachable> results = rule.getResults();
        if (results.isEmpty()) {
            return false;
        }
        for (NamedAttachable result : results.keySet()) {
            if (!(result instanceof UnitType unitType)) {
                return false;
            }
            int idx = graph.indexOf(unitType);
            if (idx < 0 || (air ? !profile.isAirCombatUnit(idx) : !profile.isLandCombatUnit(idx))) {
                return false;
            }
        }
        return true;
    }

    /** True if the player owns a non-water territory holding a unit that can produce units. */
    private static boolean hasPlacementSite(SearchState state, TerritoryGraph graph, GamePlayer player) {
        int playerIdx = graph.indexOf(player);
        if (playerIdx < 0) {
            return false;
        }
        int types = graph.unitTypeCount();
        for (int t = 0; t < graph.size(); t++) {
            if (graph.isWater(t) || state.owner(t) != playerIdx) {
                continue;
            }
            for (int ty = 0; ty < types; ty++) {
                if (graph.canProduceUnits(ty) && state.unitCount(t, playerIdx, ty) > 0) {
                    return true;
                }
            }
        }
        return false;
    }

    private static final class Candidate {
        final ProductionRule rule;
        final int cost;
        final boolean offense; // attack-leaning (vs defense-leaning); irrelevant for air, set true

        Candidate(ProductionRule rule, int cost, boolean offense) {
            this.rule = rule;
            this.cost = cost;
            this.offense = offense;
        }
    }
}
