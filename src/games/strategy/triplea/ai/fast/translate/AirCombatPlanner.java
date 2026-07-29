package games.strategy.triplea.ai.fast.translate;

import games.strategy.engine.data.GameData;
import games.strategy.engine.data.GameMap;
import games.strategy.engine.data.GamePlayer;
import games.strategy.engine.data.MoveDescription;
import games.strategy.engine.data.RelationshipTracker;
import games.strategy.engine.data.Route;
import games.strategy.engine.data.Territory;
import games.strategy.engine.data.Unit;
import games.strategy.triplea.Properties;
import games.strategy.triplea.ai.fast.ClaudeBrain;
import games.strategy.triplea.ai.fast.board.TerritoryGraph;
import games.strategy.triplea.ai.fast.combat.DeterministicCombatModel;
import games.strategy.triplea.ai.fast.combat.DeterministicCombatModel.BattleResult;
import games.strategy.triplea.ai.fast.combat.UnitProfile;
import games.strategy.triplea.ai.fast.tactics.CombinedMove;
import games.strategy.triplea.ai.fast.tactics.Tactic;
import games.strategy.triplea.ai.fast.tactics.TacticMove;
import games.strategy.triplea.attachments.UnitAttachment;
import games.strategy.triplea.delegate.Matches;
import games.strategy.triplea.delegate.remote.IMoveDelegate;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Predicate;

/**
 * Flies our air units into combat at their full movement range, then leaves the surviving planes for
 * {@link AirLandingPlanner} to bring home in the noncombat phase. Runs on real engine objects (not
 * the int-count search abstraction) because air range, multi-hop routing and landing feasibility are
 * far more reliable to compute with the engine's own {@link GameMap#getRouteForUnit} and validation
 * than to re-derive in the abstraction.
 *
 * <p>Three strike types, generated in decreasing confidence:
 * <ul>
 *   <li><b>Land/amphibious support</b> — territories our ground units are already assaulting this
 *       turn. Air softens the defender, the land stack absorbs casualties, and each plane flies home.
 *       Capped per target ({@link #MAX_AIR_PER_LAND_TARGET}, and never more planes than defenders) so
 *       we don't dogpile one stack with the whole air force.
 *   <li><b>Undefended enemy sea zones</b> — unescorted transports, free kills; capped at roughly the
 *       ship count so a lone transport doesn't attract a dozen planes.
 *   <li><b>Escorted enemy fleets</b> — a strength-aware pass ({@link #planEscortedFleets}) that models
 *       the pooled reachable air against the fleet's defence and commits <i>all-or-nothing</i> only
 *       when the raid is modelled to win with a positive TUV swing. Under-strength raids (which would
 *       just feed planes to the escort) are never launched.
 * </ul>
 *
 * <p>Air based in a territory that is itself under credible ground threat is held back for defence
 * (see {@link #isOriginThreatened}) rather than sent on offence. Each plane is submitted as its own
 * {@link MoveDescription} so one plane that can't land can never sabotage another's strike — or a
 * land attack. A round-trip landing pre-filter keeps a plane from picking a target the engine would
 * reject for a one-way flight.
 */
public final class AirCombatPlanner {
    private static final double LAND_CAPTURE_BONUS = 5.0;
    private static final int MAX_AIR_PER_LAND_TARGET = 6;
    /** An adjacent enemy stack whose attack power is at least this multiple of our ground defence at a
     * territory marks that territory threatened, so its air stays home to defend. */
    private static final double THREAT_RATIO = 1.0;

    public void planAndSubmit(
            CombinedMove combatMove, IMoveDelegate delegate, GameData data, GamePlayer player, TerritoryGraph graph) {
        try {
            UnitProfile profile = UnitProfile.forGame(data, graph); // acquires its own read lock
            List<Strike> strikes = new ArrayList<>();
            int planes = 0;
            int reserved = 0;
            int escortStrikes = 0;
            try (var lock = data.acquireReadLock()) {
                RelationshipTracker rel = data.getRelationshipTracker();
                GameMap map = data.getMap();
                boolean neutralsPassable = Properties.getNeutralFlyoverAllowed(data.getProperties());
                Predicate<Territory> airPred = Matches.airCanFlyOver(player, neutralsPassable);
                Predicate<Territory> landField = Matches.airCanLandOnThisAlliedNonConqueredLandTerritory(player);
                Predicate<Territory> ownedCarrier = Matches.territoryHasOwnedCarrier(player);
                Predicate<Unit> ownedAir = Matches.unitIsAir().and(Matches.unitIsOwnedBy(player));

                // Collect our eligible air, holding back planes whose home territory is threatened.
                List<Plane> available = new ArrayList<>();
                for (Territory origin : map.getTerritories()) {
                    List<Unit> here = origin.getMatches(ownedAir);
                    if (here.isEmpty()) {
                        continue;
                    }
                    boolean threatened = isOriginThreatened(map, origin, player, rel);
                    for (Unit u : here) {
                        if (!u.hasMovementLeft()) {
                            continue;
                        }
                        planes++;
                        if (threatened) {
                            reserved++;
                            continue; // keep this plane home to defend
                        }
                        available.add(new Plane(u, origin, u.getMovementLeft()));
                    }
                }

                // Pass A: land/amphibious support + undefended sea zones, greedy per-plane with caps.
                List<Target> targets = collectSupportTargets(combatMove, map, graph, player, rel, profile);
                boolean[] assigned = new boolean[available.size()];
                if (!targets.isEmpty()) {
                    targets.sort(Comparator.comparingDouble((Target t) -> t.value).reversed());
                    for (int i = 0; i < available.size(); i++) {
                        Plane p = available.get(i);
                        Target best = null;
                        Route bestRoute = null;
                        BigDecimal bestCost = null;
                        for (Target t : targets) {
                            if (t.cap <= 0 || t.territory.equals(p.origin)) {
                                continue;
                            }
                            Optional<Route> r = map.getRouteForUnit(p.origin, t.territory, airPred, p.unit, player);
                            if (r.isEmpty()) {
                                continue;
                            }
                            BigDecimal cost = r.get().getMovementCost(p.unit);
                            if (cost.compareTo(p.moveLeft) > 0
                                    || !canLandAfter(map, t.territory, p.moveLeft.subtract(cost), airPred, landField, ownedCarrier)) {
                                continue;
                            }
                            if (best == null || t.value > best.value || (t.value == best.value && cost.compareTo(bestCost) < 0)) {
                                best = t;
                                bestRoute = r.get();
                                bestCost = cost;
                            }
                        }
                        if (best != null) {
                            strikes.add(new Strike(p.unit, p.origin, best.territory, bestRoute));
                            best.cap--;
                            assigned[i] = true;
                        }
                    }
                }

                // Pass B: escorted enemy fleets, all-or-nothing with the leftover planes.
                List<Plane> leftover = new ArrayList<>();
                for (int i = 0; i < available.size(); i++) {
                    if (!assigned[i]) {
                        leftover.add(available.get(i));
                    }
                }
                escortStrikes =
                        planEscortedFleets(strikes, leftover, map, graph, player, rel, profile, airPred, landField, ownedCarrier);
            }

            int submitted = 0;
            int rejects = 0;
            for (Strike s : strikes) {
                Optional<String> err = delegate.performMove(new MoveDescription(List.of(s.unit), s.route));
                if (err.isPresent()) {
                    rejects++;
                    ClaudeBrain.log(
                            String.format(
                                    "air-strike rejected: %s->%s: %s", s.origin.getName(), s.target.getName(), err.get()));
                } else {
                    submitted++;
                    ClaudeBrain.log(
                            String.format(
                                    "air-strike: %s %s->%s unit=%s hops=%d",
                                    player.getName(),
                                    s.origin.getName(),
                                    s.target.getName(),
                                    s.unit.getType().getName(),
                                    s.route.numberOfSteps()));
                }
            }
            if (planes > 0) {
                ClaudeBrain.log(
                        String.format(
                                "air-combat: %s planes=%d reserved=%d strikes=%d escort=%d rejects=%d",
                                player.getName(), planes, reserved, submitted, escortStrikes, rejects));
            }
        } catch (RuntimeException e) {
            ClaudeBrain.logError("air combat plan", e);
        }
    }

    /**
     * Land/amphibious support targets (from this turn's combat move) plus undefended enemy sea zones,
     * each with a plane cap so a single target never soaks up the whole air force.
     */
    private static List<Target> collectSupportTargets(
            CombinedMove combatMove,
            GameMap map,
            TerritoryGraph graph,
            GamePlayer player,
            RelationshipTracker rel,
            UnitProfile profile) {
        Map<Territory, Target> byTerritory = new LinkedHashMap<>();
        for (TacticMove tm : combatMove.moves) {
            if (tm.dstTerritory < 0) {
                continue;
            }
            if (tm.tactic == Tactic.ATTACK || tm.tactic == Tactic.SPLIT_ATTACK || tm.tactic == Tactic.AMPHIBIOUS) {
                Territory t = graph.territory(tm.dstTerritory);
                int defenders = enemyUnitCount(t, player, rel);
                if (defenders == 0) {
                    continue; // nothing to soften — the land stack captures unaided
                }
                double value = graph.production(tm.dstTerritory) + LAND_CAPTURE_BONUS;
                int cap = Math.min(MAX_AIR_PER_LAND_TARGET, Math.max(2, defenders));
                byTerritory.merge(t, new Target(t, value, cap), Target::higher);
            }
        }
        for (Territory t : map.getTerritories()) {
            if (!t.isWater()) {
                continue;
            }
            double navalTuv = 0;
            int ships = 0;
            boolean defended = false;
            for (Unit u : t.getUnitCollection()) {
                GamePlayer owner = u.getOwner();
                if (owner.equals(player) || !rel.isAtWar(player, owner)) {
                    continue;
                }
                if (u.getUnitAttachment().getDefense(owner) > 0) {
                    defended = true;
                    break; // escorted — handled by the strength-aware pass, not here
                }
                int idx = graph.indexOf(u.getType());
                if (idx >= 0) {
                    navalTuv += profile.tuv(idx);
                    ships++;
                }
            }
            if (!defended && navalTuv > 0) {
                byTerritory.put(t, new Target(t, navalTuv, Math.max(1, ships)));
            }
        }
        return new ArrayList<>(byTerritory.values());
    }

    /**
     * Strength-aware naval-air pass over escorted enemy fleets. For each defended enemy sea zone (best
     * fleet first), pools the leftover planes that can reach it and still land, models that air against
     * the fleet's defence, and commits the whole pool only when the raid is modelled to win with a
     * positive TUV swing. Planes committed to one fleet are removed from the pool for the next.
     */
    private static int planEscortedFleets(
            List<Strike> strikes,
            List<Plane> leftover,
            GameMap map,
            TerritoryGraph graph,
            GamePlayer player,
            RelationshipTracker rel,
            UnitProfile profile,
            Predicate<Territory> airPred,
            Predicate<Territory> landField,
            Predicate<Territory> ownedCarrier) {
        if (leftover.isEmpty()) {
            return 0;
        }
        List<Territory> fleets = new ArrayList<>();
        Map<Territory, Double> fleetTuv = new LinkedHashMap<>();
        for (Territory t : map.getTerritories()) {
            if (!t.isWater()) {
                continue;
            }
            double tuv = 0;
            boolean defended = false;
            for (Unit u : t.getUnitCollection()) {
                GamePlayer owner = u.getOwner();
                if (owner.equals(player) || !rel.isAtWar(player, owner)) {
                    continue;
                }
                int idx = graph.indexOf(u.getType());
                if (idx >= 0) {
                    tuv += profile.tuv(idx);
                }
                if (u.getUnitAttachment().getDefense(owner) > 0) {
                    defended = true;
                }
            }
            if (defended && tuv > 0) {
                fleets.add(t);
                fleetTuv.put(t, tuv);
            }
        }
        fleets.sort(Comparator.comparingDouble((Territory t) -> fleetTuv.get(t)).reversed());

        boolean[] used = new boolean[leftover.size()];
        int strikesLaunched = 0;
        int types = graph.unitTypeCount();
        for (Territory fleet : fleets) {
            // Pool the still-free planes that can reach this fleet and land afterward.
            List<Integer> pool = new ArrayList<>();
            List<Route> routes = new ArrayList<>();
            double[] atk = new double[types];
            for (int i = 0; i < leftover.size(); i++) {
                if (used[i]) {
                    continue;
                }
                Plane p = leftover.get(i);
                // A fleet sharing our planes' own sea zone (carrier-based air, enemy ships in the same
                // zone) yields a zero-step route, which MoveDescription rejects outright. Same guard as
                // the pass-A target loop above.
                if (fleet.equals(p.origin)) {
                    continue;
                }
                Optional<Route> r = map.getRouteForUnit(p.origin, fleet, airPred, p.unit, player);
                if (r.isEmpty()) {
                    continue;
                }
                BigDecimal cost = r.get().getMovementCost(p.unit);
                if (cost.compareTo(p.moveLeft) > 0
                        || !canLandAfter(map, fleet, p.moveLeft.subtract(cost), airPred, landField, ownedCarrier)) {
                    continue;
                }
                int idx = graph.indexOf(p.unit.getType());
                if (idx < 0) {
                    continue;
                }
                pool.add(i);
                routes.add(r.get());
                atk[idx] += 1;
            }
            if (pool.isEmpty()) {
                continue;
            }
            double[] def = new double[types];
            GamePlayer defOwner = null;
            for (Unit u : fleet.getUnitCollection()) {
                GamePlayer owner = u.getOwner();
                if (owner.equals(player) || !rel.isAtWar(player, owner)) {
                    continue;
                }
                int idx = graph.indexOf(u.getType());
                if (idx >= 0) {
                    def[idx] += 1;
                    if (defOwner == null) {
                        defOwner = owner;
                    }
                }
            }
            if (defOwner == null) {
                continue;
            }
            BattleResult result = DeterministicCombatModel.resolve(graph, profile, player, atk, defOwner, def);
            if (!result.attackerWins || result.tuvSwing <= 0) {
                continue; // an under-strength raid would just feed planes to the escort — skip it
            }
            for (int k = 0; k < pool.size(); k++) {
                int i = pool.get(k);
                used[i] = true;
                Plane p = leftover.get(i);
                strikes.add(new Strike(p.unit, p.origin, fleet, routes.get(k)));
            }
            strikesLaunched++;
        }
        return strikesLaunched;
    }

    /**
     * Whether {@code origin} is a land territory under credible ground threat — an adjacent
     * enemy-occupied land territory whose attack power is at least {@link #THREAT_RATIO} times our
     * ground defence here. Such a territory keeps its air home to help defend rather than sending it on
     * offence. Sea-based (carrier) air is never reserved this way.
     */
    private static boolean isOriginThreatened(GameMap map, Territory origin, GamePlayer player, RelationshipTracker rel) {
        if (origin.isWater()) {
            return false;
        }
        double ourDefense = 0;
        for (Unit u : origin.getUnitCollection()) {
            if (!u.isOwnedBy(player)) {
                continue;
            }
            UnitAttachment ua = u.getUnitAttachment();
            ourDefense += (double) ua.getDefense(player) * Math.max(1, ua.getDefenseRolls(player));
        }
        for (Territory nb : map.getNeighbors(origin)) {
            if (nb.isWater()) {
                continue;
            }
            double enemyAttack = 0;
            for (Unit u : nb.getUnitCollection()) {
                GamePlayer owner = u.getOwner();
                if (owner.equals(player) || !rel.isAtWar(player, owner)) {
                    continue;
                }
                UnitAttachment ua = u.getUnitAttachment();
                enemyAttack += (double) ua.getAttack(owner) * Math.max(1, ua.getAttackRolls(owner));
            }
            if (enemyAttack > 0 && enemyAttack >= ourDefense * THREAT_RATIO) {
                return true;
            }
        }
        return false;
    }

    /** Number of enemy units defending a territory (used to cap air support there). */
    private static int enemyUnitCount(Territory t, GamePlayer player, RelationshipTracker rel) {
        int count = 0;
        for (Unit u : t.getUnitCollection()) {
            GamePlayer owner = u.getOwner();
            if (!owner.equals(player) && rel.isAtWar(player, owner)) {
                count++;
            }
        }
        return count;
    }

    /**
     * Whether, after flying to {@code target}, a plane with {@code movementAfter} movement to spare can
     * still reach a friendly airfield (or an owned carrier) to land. Deliberately optimistic about the
     * post-battle board (it uses the pre-combat landing predicate); {@link AirLandingPlanner} and the
     * engine's own end-of-turn check are the backstops, but pre-filtering here keeps the plane from
     * picking a one-way target the engine would just reject.
     */
    private static boolean canLandAfter(
            GameMap map,
            Territory target,
            BigDecimal movementAfter,
            Predicate<Territory> airPred,
            Predicate<Territory> landField,
            Predicate<Territory> ownedCarrier) {
        if (movementAfter.signum() <= 0) {
            return false; // no fuel left to leave an enemy target — a one-way trip
        }
        for (Territory c : map.getNeighborsByMovementCost(target, movementAfter, airPred)) {
            if (landField.test(c) || (c.isWater() && ownedCarrier.test(c))) {
                return true;
            }
        }
        return false;
    }

    /** One of our air units at its origin, with the movement it has left this turn. */
    private record Plane(Unit unit, Territory origin, BigDecimal moveLeft) {}

    /** A strike destination with a remaining plane {@code cap} (mutated as planes are assigned). */
    private static final class Target {
        final Territory territory;
        final double value;
        int cap;

        Target(Territory territory, double value, int cap) {
            this.territory = territory;
            this.value = value;
            this.cap = cap;
        }

        /** Merge two targets for the same territory: keep the higher value and the larger cap. */
        static Target higher(Target a, Target b) {
            Target keep = a.value >= b.value ? a : b;
            keep.cap = Math.max(a.cap, b.cap);
            return keep;
        }
    }

    private record Strike(Unit unit, Territory origin, Territory target, Route route) {}
}
