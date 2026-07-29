package games.strategy.triplea.ai.fast.translate;

import games.strategy.engine.data.GameData;
import games.strategy.engine.data.GameMap;
import games.strategy.engine.data.GamePlayer;
import games.strategy.engine.data.MoveDescription;
import games.strategy.engine.data.Route;
import games.strategy.engine.data.Territory;
import games.strategy.engine.data.Unit;
import games.strategy.triplea.Properties;
import games.strategy.triplea.ai.fast.ClaudeBrain;
import games.strategy.triplea.delegate.Matches;
import games.strategy.triplea.delegate.move.validation.AirMovementValidator;
import games.strategy.triplea.delegate.remote.IMoveDelegate;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Noncombat-phase counterpart to {@link AirCombatPlanner}: flies every one of our planes that can no
 * longer land where it currently sits (typically a plane left over an enemy sea zone or in a
 * territory it helped capture this turn — air cannot land in a just-conquered territory) to the
 * nearest friendly airfield or carrier it can still reach. Without this the engine's
 * {@code AirThatCantLandUtil} silently destroys those planes at the end of the turn, which would make
 * attacking with air strictly worse than leaving it idle.
 *
 * <p>Mirrors the engine's own end-of-turn feasibility test ({@link AirMovementValidator#canLand}) to
 * decide which planes are stranded, then leans on {@link GameMap#getRouteForUnit} and the delegate's
 * legality check to land them. Each plane is tried against its reachable landing spots in nearest-
 * first order so a full carrier (or any one rejected spot) falls through to the next candidate rather
 * than dooming the plane.
 */
public final class AirLandingPlanner {
    private static final int MAX_LANDING_CANDIDATES = 6;

    public void landStrandedAir(IMoveDelegate delegate, GameData data, GamePlayer player) {
        try {
            List<Landing> landings = new ArrayList<>();
            int stranded = 0;
            try (var lock = data.acquireReadLock()) {
                GameMap map = data.getMap();
                boolean neutralsPassable = Properties.getNeutralFlyoverAllowed(data.getProperties());
                Predicate<Territory> airPred = Matches.airCanFlyOver(player, neutralsPassable);
                Predicate<Territory> landField = Matches.airCanLandOnThisAlliedNonConqueredLandTerritory(player);
                Predicate<Territory> ownedCarrier = Matches.territoryHasOwnedCarrier(player);
                Predicate<Unit> ownedAir = Matches.unitIsAir().and(Matches.unitIsOwnedBy(player));

                for (Territory from : map.getTerritories()) {
                    List<Unit> air = from.getMatches(ownedAir);
                    if (air.isEmpty() || AirMovementValidator.canLand(air, from, player, data)) {
                        continue; // no air here, or the whole stack can already land where it is
                    }
                    for (Unit u : air) {
                        stranded++;
                        List<Route> routes = landingRoutes(map, from, u, player, airPred, landField, ownedCarrier);
                        if (routes.isEmpty()) {
                            ClaudeBrain.log(
                                    String.format(
                                            "air-strand: %s %s at %s has no reachable landing",
                                            player.getName(), u.getType().getName(), from.getName()));
                            continue;
                        }
                        landings.add(new Landing(u, from, routes));
                    }
                }
            }

            int landed = 0;
            for (Landing l : landings) {
                boolean ok = false;
                for (Route route : l.routes) {
                    Optional<String> err = delegate.performMove(new MoveDescription(List.of(l.unit), route));
                    if (err.isEmpty()) {
                        landed++;
                        ok = true;
                        ClaudeBrain.log(
                                String.format(
                                        "air-land: %s %s->%s unit=%s",
                                        player.getName(), l.from.getName(), route.getEnd().getName(),
                                        l.unit.getType().getName()));
                        break;
                    }
                }
                if (!ok) {
                    ClaudeBrain.log(
                            String.format(
                                    "air-land failed: %s %s at %s (all %d candidates rejected)",
                                    player.getName(), l.unit.getType().getName(), l.from.getName(), l.routes.size()));
                }
            }
            if (stranded > 0) {
                ClaudeBrain.log(
                        String.format(
                                "air-landing: %s stranded=%d landed=%d", player.getName(), stranded, landed));
            }
        } catch (RuntimeException e) {
            ClaudeBrain.logError("air landing plan", e);
        }
    }

    /**
     * Reachable landing spots for one plane, nearest-first, land airfields preferred over carriers
     * (an airfield can't be sunk and has no capacity limit). Capped at {@link #MAX_LANDING_CANDIDATES}
     * so a plane with a huge reachable set doesn't build dozens of routes.
     */
    private static List<Route> landingRoutes(
            GameMap map,
            Territory from,
            Unit plane,
            GamePlayer player,
            Predicate<Territory> airPred,
            Predicate<Territory> landField,
            Predicate<Territory> ownedCarrier) {
        BigDecimal moveLeft = plane.getMovementLeft();
        if (moveLeft.signum() <= 0) {
            return List.of(); // no movement to escape with
        }
        Set<Territory> reachable = map.getNeighborsByMovementCost(from, moveLeft, airPred);
        List<Candidate> candidates = new ArrayList<>();
        for (Territory c : reachable) {
            if (c.equals(from)) {
                continue;
            }
            boolean isField = landField.test(c);
            boolean isCarrier = !isField && c.isWater() && ownedCarrier.test(c);
            if (!isField && !isCarrier) {
                continue;
            }
            Optional<Route> r = map.getRouteForUnit(from, c, airPred, plane, player);
            if (r.isEmpty()) {
                continue;
            }
            BigDecimal cost = r.get().getMovementCost(plane);
            if (cost.compareTo(moveLeft) > 0) {
                continue;
            }
            candidates.add(new Candidate(r.get(), cost, isField));
        }
        candidates.sort(
                Comparator.comparing((Candidate c) -> c.isField ? 0 : 1).thenComparing(c -> c.cost));
        List<Route> routes = new ArrayList<>();
        for (Candidate c : candidates) {
            routes.add(c.route);
            if (routes.size() >= MAX_LANDING_CANDIDATES) {
                break;
            }
        }
        return routes;
    }

    private record Candidate(Route route, BigDecimal cost, boolean isField) {}

    private record Landing(Unit unit, Territory from, List<Route> routes) {}
}
