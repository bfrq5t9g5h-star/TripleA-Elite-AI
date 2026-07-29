package games.strategy.triplea.ai.fast.translate;

import games.strategy.engine.data.GameData;
import games.strategy.engine.data.GamePlayer;
import games.strategy.engine.data.MoveDescription;
import games.strategy.engine.data.Route;
import games.strategy.engine.data.Territory;
import games.strategy.engine.data.Unit;
import games.strategy.triplea.ai.fast.ClaudeBrain;
import games.strategy.triplea.ai.fast.board.TerritoryGraph;
import games.strategy.triplea.ai.fast.tactics.CombinedMove;
import games.strategy.triplea.ai.fast.tactics.Tactic;
import games.strategy.triplea.ai.fast.tactics.TacticMove;
import games.strategy.triplea.attachments.UnitAttachment;
import games.strategy.triplea.delegate.remote.IMoveDelegate;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Translates a search-chosen {@link CombinedMove}'s {@link TacticMove}s into real {@link Unit}/
 * {@link Route}/{@link MoveDescription} calls through {@link IMoveDelegate}. Only the root move
 * ever touches real engine objects — everything upstream of this class works purely with the
 * int-indexed {@code TerritoryGraph}/{@code SearchState} abstraction. ATTACK/SPLIT_ATTACK moves
 * are always single-hop (front territories are adjacent to their target by definition), so no
 * multi-step pathfinding is needed here for M2's land-only tactics.
 */
public final class RootMoveMaterializer {
    public void submitCombatMoves(
            CombinedMove move, IMoveDelegate delegate, GameData data, GamePlayer player, TerritoryGraph graph) {
        for (TacticMove tm : move.moves) {
            if (tm.tactic == Tactic.ATTACK
                    || tm.tactic == Tactic.SPLIT_ATTACK
                    || tm.tactic == Tactic.SEA_ATTACK
                    || tm.tactic == Tactic.AMPHIBIOUS) {
                submitOne(tm, delegate, data, player, graph);
            }
        }
    }

    public void submitNonCombatMoves(
            CombinedMove move, IMoveDelegate delegate, GameData data, GamePlayer player, TerritoryGraph graph) {
        for (TacticMove tm : move.moves) {
            if (tm.tactic == Tactic.RETREAT || tm.tactic == Tactic.REINFORCE_ONE) {
                submitOne(tm, delegate, data, player, graph);
            } else if (tm.tactic == Tactic.LOAD_AND_SAIL) {
                submitLoadAndSail(tm, delegate, data, player, graph);
            }
        }
    }

    /**
     * Materializes a LOAD_AND_SAIL as the engine's own AI does (see {@code ProMoveUtils}/
     * {@code MoveBatcher}): first a load {@link MoveDescription} carrying a {@code unit -> transport}
     * map on the one-step route {@code land -> transportSeaZone}, then — if the fleet must reposition —
     * a plain move of the transports plus their loaded troops along the water route to the staging sea
     * zone. Troops are packed onto transports by real remaining capacity; any that don't fit are
     * dropped rather than risking an illegal move. A rejected load skips the sail; nothing throws.
     */
    private void submitLoadAndSail(
            TacticMove tm, IMoveDelegate delegate, GameData data, GamePlayer player, TerritoryGraph graph) {
        try {
            int[] via = tm.via;
            if (via == null || via.length < 2) {
                return;
            }
            boolean sailing = via.length > 2;
            Territory landT;
            Territory seaT;
            List<Unit> loaded;
            Map<Unit, Unit> unitsToTransports;
            List<Unit> transportsUsed;
            try (var lock = data.acquireReadLock()) {
                landT = graph.territory(via[0]);
                seaT = graph.territory(via[1]);
                List<Unit> troops = selectUnits(landT, player, graph, tm.unitCounts);
                if (troops.isEmpty()) {
                    return;
                }
                List<Unit> transports = availableTransports(seaT, player, sailing);
                if (transports.isEmpty()) {
                    return;
                }
                // Remaining capacity per transport, net of anything already aboard from a prior turn.
                Map<Unit, Integer> remaining = new HashMap<>();
                for (Unit tr : transports) {
                    int cap = tr.getType().getUnitAttachment().getTransportCapacity();
                    for (Unit carried : tr.getTransporting()) {
                        cap -= carried.getType().getUnitAttachment().getTransportCost();
                    }
                    remaining.put(tr, cap);
                }
                unitsToTransports = new LinkedHashMap<>();
                Set<Unit> used = new LinkedHashSet<>();
                loaded = new ArrayList<>();
                for (Unit u : troops) {
                    int cost = u.getType().getUnitAttachment().getTransportCost();
                    if (cost <= 0) {
                        continue;
                    }
                    for (Unit tr : transports) {
                        if (remaining.get(tr) >= cost) {
                            unitsToTransports.put(u, tr);
                            remaining.put(tr, remaining.get(tr) - cost);
                            used.add(tr);
                            loaded.add(u);
                            break;
                        }
                    }
                }
                if (loaded.isEmpty()) {
                    return;
                }
                transportsUsed = new ArrayList<>(used);
            }

            // 1) Load: troops board the transports in the adjacent sea zone.
            Optional<String> loadError =
                    delegate.performMove(new MoveDescription(loaded, new Route(landT, seaT), unitsToTransports));
            if (loadError.isPresent()) {
                ClaudeBrain.log(
                        String.format(
                                "load rejected: %d troop(s) %s->%s: %s",
                                loaded.size(), landT.getName(), seaT.getName(), loadError.get()));
                return; // nothing loaded, so nothing to sail
            }

            // 2) Sail: the loaded fleet moves to the staging sea zone next to the enemy coast.
            if (sailing) {
                Territory[] rest = new Territory[via.length - 2];
                for (int i = 2; i < via.length; i++) {
                    rest[i - 2] = graph.territory(via[i]);
                }
                Territory staging = rest[rest.length - 1];
                List<Unit> fleet = new ArrayList<>(transportsUsed);
                fleet.addAll(loaded);
                Optional<String> sailError = delegate.performMove(new MoveDescription(fleet, new Route(seaT, rest)));
                if (sailError.isPresent()) {
                    ClaudeBrain.log(
                            String.format(
                                    "sail rejected: fleet %s->%s: %s", seaT.getName(), staging.getName(), sailError.get()));
                    return;
                }
                ClaudeBrain.log(
                        String.format(
                                "load: %s %s->%s troops=%d transports=%d hops=%d",
                                player.getName(),
                                landT.getName(),
                                staging.getName(),
                                loaded.size(),
                                transportsUsed.size(),
                                rest.length));
            } else {
                ClaudeBrain.log(
                        String.format(
                                "load: %s %s->%s troops=%d transports=%d hops=0",
                                player.getName(), landT.getName(), seaT.getName(), loaded.size(), transportsUsed.size()));
            }
        } catch (RuntimeException e) {
            ClaudeBrain.logError("materialize LOAD_AND_SAIL", e);
        }
    }

    /** Owned transports in a sea zone (optionally only those with movement left, needed for sailing). */
    private static List<Unit> availableTransports(Territory seaZone, GamePlayer player, boolean requireMovement) {
        List<Unit> transports = new ArrayList<>();
        for (Unit u : seaZone.getUnitCollection().getUnits()) {
            if (!u.isOwnedBy(player)) {
                continue;
            }
            UnitAttachment ua = u.getType().getUnitAttachment();
            if (!ua.isSea() || ua.getTransportCapacity() <= 0) {
                continue;
            }
            if (requireMovement && !u.hasMovementLeft()) {
                continue;
            }
            transports.add(u);
        }
        return transports;
    }

    private void submitOne(
            TacticMove tm, IMoveDelegate delegate, GameData data, GamePlayer player, TerritoryGraph graph) {
        try {
            Territory src;
            Territory dst;
            List<Unit> chosen;
            try (var lock = data.acquireReadLock()) {
                src = graph.territory(tm.srcTerritory);
                dst = graph.territory(tm.dstTerritory);
                chosen = selectUnits(src, player, graph, tm.unitCounts);
            }
            if (chosen.isEmpty()) {
                return;
            }
            Route route = new Route(src, dst);
            Optional<String> error = delegate.performMove(new MoveDescription(chosen, route));
            error.ifPresent(
                    msg ->
                            ClaudeBrain.log(
                                    String.format(
                                            "move rejected: %s %s->%s: %s",
                                            tm.tactic, src.getName(), dst.getName(), msg)));
        } catch (RuntimeException e) {
            ClaudeBrain.logError("materialize " + tm.tactic, e);
        }
    }

    /**
     * Picks up to {@code wantCounts[type]} units of each type, skipping any that have already
     * used their movement this turn ({@link Unit#hasMovementLeft()}) — the generator only sees
     * aggregate counts, not individual units' movement state, so this can legitimately come up
     * short of the plan; sending fewer units is fine, submitting an illegal move is not.
     */
    private static List<Unit> selectUnits(Territory src, GamePlayer player, TerritoryGraph graph, int[] wantCounts) {
        int[] taken = new int[wantCounts.length];
        List<Unit> chosen = new ArrayList<>();
        for (Unit u : src.getUnitCollection().getUnits()) {
            if (!u.isOwnedBy(player) || !u.hasMovementLeft()) {
                continue;
            }
            int ty = graph.indexOf(u.getType());
            if (ty < 0 || taken[ty] >= wantCounts[ty]) {
                continue;
            }
            chosen.add(u);
            taken[ty]++;
        }
        return chosen;
    }
}
