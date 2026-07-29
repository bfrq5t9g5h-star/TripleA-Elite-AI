package games.strategy.triplea.ai.fast.combat;

import games.strategy.engine.data.GameData;
import games.strategy.engine.data.GamePlayer;
import games.strategy.engine.data.ResourceCollection;
import games.strategy.engine.data.UnitType;
import games.strategy.triplea.Constants;
import games.strategy.triplea.ai.fast.board.TerritoryGraph;
import games.strategy.triplea.attachments.UnitAttachment;
import games.strategy.triplea.util.TuvUtils;

import java.util.Map;
import java.util.WeakHashMap;

/**
 * Cached per-unit-type combat stats that do NOT depend on which player owns/uses the unit (hit
 * points, first-strike, air/sea/infrastructure flags, TUV). Attack/defense/rolls/movement are
 * intentionally NOT cached here — they take a {@code GamePlayer} in the engine API because tech
 * advances change them mid-game, so {@link DeterministicCombatModel} reads those live via
 * {@code UnitAttachment.getAttack(GamePlayer)} etc. rather than risking a stale cache.
 */
public final class UnitProfile {
    private static final Map<GameData, UnitProfile> CACHE = new WeakHashMap<>();

    private final int[] hitPoints;
    private final boolean[] firstStrike;
    private final boolean[] isAir;
    private final boolean[] isSea;
    private final boolean[] isInfrastructure;
    private final int[] tuv;
    private final int[] byTuvAscending;
    private final int[] transportCapacity; // cost-units a transport can carry (0 == not a transport)
    private final int[] transportCost; // cost-units a unit occupies when loaded (<=0 == not transportable)

    private UnitProfile(
            int[] hitPoints,
            boolean[] firstStrike,
            boolean[] isAir,
            boolean[] isSea,
            boolean[] isInfrastructure,
            int[] tuv,
            int[] byTuvAscending,
            int[] transportCapacity,
            int[] transportCost) {
        this.hitPoints = hitPoints;
        this.firstStrike = firstStrike;
        this.isAir = isAir;
        this.isSea = isSea;
        this.isInfrastructure = isInfrastructure;
        this.tuv = tuv;
        this.byTuvAscending = byTuvAscending;
        this.transportCapacity = transportCapacity;
        this.transportCost = transportCost;
    }

    public static synchronized UnitProfile forGame(GameData data, TerritoryGraph graph) {
        UnitProfile cached = CACHE.get(data);
        if (cached != null) {
            return cached;
        }
        int n = graph.unitTypeCount();
        int[] hitPoints = new int[n];
        boolean[] firstStrike = new boolean[n];
        boolean[] isAir = new boolean[n];
        boolean[] isSea = new boolean[n];
        boolean[] isInfrastructure = new boolean[n];
        int[] tuv = new int[n];
        int[] transportCapacity = new int[n];
        int[] transportCost = new int[n];
        Integer[] order = new Integer[n];
        try (var lock = data.acquireReadLock()) {
            // Real material value: the unit's PU production cost, the way the engine's own TUV works
            // (and ClaudeScore already does). The per-unit `tuv` attachment is unset on this map, so
            // UnitAttachment.getTuv() returns its -1 sentinel — using that directly would invert every
            // material comparison in PositionEvaluator and DeterministicCombatModel.
            Map<GamePlayer, Map<UnitType, ResourceCollection>> tuvCosts =
                    TuvUtils.getResourceCostsForTuv(data, false);
            for (int i = 0; i < n; i++) {
                UnitType unitType = graph.unitType(i);
                UnitAttachment ua = unitType.getUnitAttachment();
                hitPoints[i] = Math.max(1, ua.getHitPoints());
                firstStrike[i] = ua.getIsFirstStrike();
                isAir[i] = ua.isAir();
                isSea[i] = ua.isSea();
                isInfrastructure[i] = ua.isInfrastructure();
                tuv[i] = puCost(unitType, tuvCosts, ua);
                transportCapacity[i] = ua.getTransportCapacity();
                transportCost[i] = ua.getTransportCost();
                order[i] = i;
            }
        }
        java.util.Arrays.sort(order, (a, b) -> Integer.compare(tuv[a], tuv[b]));
        int[] byTuvAscending = new int[n];
        for (int i = 0; i < n; i++) {
            byTuvAscending[i] = order[i];
        }
        UnitProfile built =
                new UnitProfile(
                        hitPoints,
                        firstStrike,
                        isAir,
                        isSea,
                        isInfrastructure,
                        tuv,
                        byTuvAscending,
                        transportCapacity,
                        transportCost);
        CACHE.put(data, built);
        return built;
    }

    /**
     * PU production cost of a unit type, used as its TUV. Reads the engine's per-player cost table
     * (any player's entry — costs are identical across powers at game start); falls back to a declared
     * {@code tuv} attachment or a floor of 1 so material value is always strictly positive.
     */
    private static int puCost(
            UnitType unitType,
            Map<GamePlayer, Map<UnitType, ResourceCollection>> costs,
            UnitAttachment ua) {
        for (Map<UnitType, ResourceCollection> perType : costs.values()) {
            ResourceCollection cost = perType.get(unitType);
            if (cost != null) {
                int pus = cost.getQuantity(Constants.PUS);
                if (pus > 0) {
                    return pus;
                }
            }
        }
        int declared = ua.getTuv();
        return declared > 0 ? declared : 1;
    }

    public boolean isLandCombatUnit(int unitTypeIdx) {
        return !isAir[unitTypeIdx] && !isSea[unitTypeIdx] && !isInfrastructure[unitTypeIdx];
    }

    /** An air unit that actually fights (fighter/tactical/bomber), excluding air infrastructure. */
    public boolean isAirCombatUnit(int unitTypeIdx) {
        return isAir[unitTypeIdx] && !isInfrastructure[unitTypeIdx];
    }

    public boolean isSea(int unitTypeIdx) {
        return isSea[unitTypeIdx];
    }

    /** A sea unit that can carry other units — i.e. a transport (capacity measured in cost-units). */
    public boolean isTransport(int unitTypeIdx) {
        return isSea[unitTypeIdx] && transportCapacity[unitTypeIdx] > 0;
    }

    /** Cost-units this transport can carry, or 0 if it is not a transport. */
    public int transportCapacity(int unitTypeIdx) {
        return transportCapacity[unitTypeIdx];
    }

    /** Cost-units this unit occupies when loaded; {@code <= 0} means it cannot be sea-transported. */
    public int transportCost(int unitTypeIdx) {
        return transportCost[unitTypeIdx];
    }

    /** Whether this unit can be carried by a sea transport at all. */
    public boolean isTransportable(int unitTypeIdx) {
        return transportCost[unitTypeIdx] > 0;
    }

    public boolean isAir(int unitTypeIdx) {
        return isAir[unitTypeIdx];
    }

    /** Non-combat scenery (factories, AA on some rule sets): counted for material but not "force". */
    public boolean isInfrastructure(int unitTypeIdx) {
        return isInfrastructure[unitTypeIdx];
    }

    public int hitPoints(int unitTypeIdx) {
        return hitPoints[unitTypeIdx];
    }

    public boolean isFirstStrike(int unitTypeIdx) {
        return firstStrike[unitTypeIdx];
    }

    public int tuv(int unitTypeIdx) {
        return tuv[unitTypeIdx];
    }

    /** Unit-type indices sorted cheapest-first — used for the paper's cheapest-unit-removed-first rule. */
    public int[] unitTypesByTuvAscending() {
        return byTuvAscending;
    }
}
