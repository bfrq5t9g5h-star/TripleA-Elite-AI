package games.strategy.triplea.ai.fast.board;

import games.strategy.engine.data.GameData;
import games.strategy.engine.data.GameMap;
import games.strategy.engine.data.GamePlayer;
import games.strategy.engine.data.Territory;
import games.strategy.engine.data.UnitType;
import games.strategy.triplea.attachments.TerritoryAttachment;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Static per-game topology/index cache: territory adjacency, production/victory-city values, and
 * player/unit-type index tables. Built once per {@link GameData} instance and cached by identity,
 * since none of this changes for the lifetime of a single game. Search operates against these
 * dense int indices rather than the live engine objects.
 */
public final class TerritoryGraph {
    private static final Map<GameData, TerritoryGraph> CACHE = new WeakHashMap<>();

    private final Territory[] territories;
    private final Map<Territory, Integer> territoryIndex;
    private final boolean[] water;
    private final int[] production;
    private final int[] victoryCity;
    private final int[][] neighbors;

    private final GamePlayer[] players;
    private final Map<GamePlayer, Integer> playerIndex;

    private final UnitType[] unitTypes;
    private final Map<UnitType, Integer> unitTypeIndex;
    private final boolean[] canProduceUnits;

    private TerritoryGraph(
            Territory[] territories,
            Map<Territory, Integer> territoryIndex,
            boolean[] water,
            int[] production,
            int[] victoryCity,
            int[][] neighbors,
            GamePlayer[] players,
            Map<GamePlayer, Integer> playerIndex,
            UnitType[] unitTypes,
            Map<UnitType, Integer> unitTypeIndex,
            boolean[] canProduceUnits) {
        this.territories = territories;
        this.territoryIndex = territoryIndex;
        this.water = water;
        this.production = production;
        this.victoryCity = victoryCity;
        this.neighbors = neighbors;
        this.players = players;
        this.playerIndex = playerIndex;
        this.unitTypes = unitTypes;
        this.unitTypeIndex = unitTypeIndex;
        this.canProduceUnits = canProduceUnits;
    }

    public static synchronized TerritoryGraph forGame(GameData data) {
        TerritoryGraph cached = CACHE.get(data);
        if (cached != null) {
            return cached;
        }
        TerritoryGraph built = build(data);
        CACHE.put(data, built);
        return built;
    }

    private static TerritoryGraph build(GameData data) {
        try (var lock = data.acquireReadLock()) {
            GameMap map = data.getMap();
            List<Territory> territoryList = map.getTerritories();
            int n = territoryList.size();
            Territory[] territories = territoryList.toArray(new Territory[0]);
            Map<Territory, Integer> territoryIndex = new HashMap<>(n * 2);
            for (int i = 0; i < n; i++) {
                territoryIndex.put(territories[i], i);
            }

            boolean[] water = new boolean[n];
            int[] production = new int[n];
            int[] victoryCity = new int[n];
            int[][] neighbors = new int[n][];
            for (int i = 0; i < n; i++) {
                Territory t = territories[i];
                water[i] = t.isWater();
                production[i] = TerritoryAttachment.getProduction(t);
                victoryCity[i] =
                        TerritoryAttachment.get(t).map(TerritoryAttachment::getVictoryCity).orElse(0);
                Set<Territory> neighborSet = map.getNeighbors(t);
                int[] idx = new int[neighborSet.size()];
                int k = 0;
                for (Territory nb : neighborSet) {
                    Integer nbIdx = territoryIndex.get(nb);
                    if (nbIdx != null) {
                        idx[k++] = nbIdx;
                    }
                }
                neighbors[i] = k == idx.length ? idx : java.util.Arrays.copyOf(idx, k);
            }

            List<GamePlayer> playerList = data.getPlayerList().getPlayers();
            GamePlayer[] players = playerList.toArray(new GamePlayer[0]);
            Map<GamePlayer, Integer> playerIndex = new HashMap<>(players.length * 2);
            for (int i = 0; i < players.length; i++) {
                playerIndex.put(players[i], i);
            }

            UnitType[] unitTypes = data.getUnitTypeList().getAllUnitTypes().toArray(new UnitType[0]);
            Map<UnitType, Integer> unitTypeIndex = new HashMap<>(unitTypes.length * 2);
            boolean[] canProduceUnits = new boolean[unitTypes.length];
            for (int i = 0; i < unitTypes.length; i++) {
                unitTypeIndex.put(unitTypes[i], i);
                canProduceUnits[i] = unitTypes[i].getUnitAttachment().canProduceUnits();
            }

            return new TerritoryGraph(
                    territories,
                    territoryIndex,
                    water,
                    production,
                    victoryCity,
                    neighbors,
                    players,
                    playerIndex,
                    unitTypes,
                    unitTypeIndex,
                    canProduceUnits);
        }
    }

    public int size() {
        return territories.length;
    }

    public Territory territory(int i) {
        return territories[i];
    }

    public int indexOf(Territory t) {
        Integer i = territoryIndex.get(t);
        return i == null ? -1 : i;
    }

    public boolean isWater(int i) {
        return water[i];
    }

    public int production(int i) {
        return production[i];
    }

    public int victoryCity(int i) {
        return victoryCity[i];
    }

    public int[] neighbors(int i) {
        return neighbors[i];
    }

    public int playerCount() {
        return players.length;
    }

    public GamePlayer player(int i) {
        return players[i];
    }

    public int indexOf(GamePlayer p) {
        Integer i = playerIndex.get(p);
        return i == null ? -1 : i;
    }

    public int unitTypeCount() {
        return unitTypes.length;
    }

    public UnitType unitType(int i) {
        return unitTypes[i];
    }

    public int indexOf(UnitType t) {
        Integer i = unitTypeIndex.get(t);
        return i == null ? -1 : i;
    }

    public boolean canProduceUnits(int unitTypeIdx) {
        return canProduceUnits[unitTypeIdx];
    }
}
