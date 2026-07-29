/*
 * Decompiled with CFR 0.152.
 * 
 * Could not load the following classes:
 *  lombok.Generated
 */
package games.strategy.triplea.ai.pro;

import games.strategy.engine.data.GameData;
import games.strategy.engine.data.GamePlayer;
import games.strategy.engine.data.GameState;
import games.strategy.engine.data.Territory;
import games.strategy.engine.data.Unit;
import games.strategy.engine.data.UnitType;
import games.strategy.triplea.Properties;
import games.strategy.triplea.ai.pro.AbstractProAi;
import games.strategy.triplea.ai.pro.data.ProPurchaseOption;
import games.strategy.triplea.ai.pro.data.ProPurchaseOptionMap;
import games.strategy.triplea.ai.pro.data.ProTerritory;
import games.strategy.triplea.attachments.TerritoryAttachment;
import games.strategy.triplea.delegate.Matches;
import games.strategy.triplea.util.TuvCostsCalculator;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.annotation.Nullable;
import lombok.Generated;
import org.triplea.java.collections.CollectionUtils;
import org.triplea.java.collections.IntegerMap;

public class ProData {
    private boolean isSimulation = false;
    private double winPercentage = 95.0;
    private double minWinPercentage = 75.0;
    @Nullable
    private Territory myCapital = null;
    private List<Territory> myUnitTerritories = new ArrayList<Territory>();
    private Map<Unit, Territory> unitTerritoryMap = new HashMap<Unit, Territory>();
    private IntegerMap<UnitType> unitValueMap = new IntegerMap();
    @Nullable
    private ProPurchaseOptionMap purchaseOptions = null;
    private final Set<Unit> unitsToBeConsumed = new HashSet<Unit>();
    private double minCostPerHitPoint = Double.MAX_VALUE;
    private AbstractProAi proAi;
    private GameData data;
    private GamePlayer player;

    public void initialize(AbstractProAi proAi) {
        this.hiddenInitialize(proAi, proAi.getGameData(), proAi.getGamePlayer(), false);
    }

    public void initializeSimulation(AbstractProAi proAi, GameData data, GamePlayer player) {
        this.hiddenInitialize(proAi, data, player, true);
    }

    public Territory getUnitTerritory(Unit unit) {
        return this.unitTerritoryMap.get(unit);
    }

    public int getUnitValue(UnitType type) {
        return this.unitValueMap.getInt(type);
    }

    private void hiddenInitialize(AbstractProAi proAi, GameData data, GamePlayer player, boolean isSimulation) {
        this.proAi = proAi;
        this.data = data;
        this.player = player;
        this.isSimulation = isSimulation;
        if (!Properties.getLowLuck(data.getProperties())) {
            this.winPercentage = 90.0;
            this.minWinPercentage = 65.0;
        }
        this.myCapital = TerritoryAttachment.getFirstOwnedCapitalOrFirstUnownedCapital(player, data.getMap()).orElse(null);
        this.myUnitTerritories = CollectionUtils.getMatches(data.getMap().getTerritories(), Matches.territoryHasUnitsOwnedBy(player));
        this.unitTerritoryMap = ProData.newUnitTerritoryMap(data);
        this.unitValueMap = new TuvCostsCalculator().getCostsForTuv(player);
        this.purchaseOptions = new ProPurchaseOptionMap(player, data);
        this.minCostPerHitPoint = this.getMinCostPerHitPoint(this.purchaseOptions.getLandOptions());
    }

    private static Map<Unit, Territory> newUnitTerritoryMap(GameState data) {
        HashMap<Unit, Territory> unitTerritoryMap = new HashMap<Unit, Territory>();
        for (Territory t : data.getMap().getTerritories()) {
            for (Unit u : t.getUnits()) {
                unitTerritoryMap.put(u, t);
            }
        }
        return unitTerritoryMap;
    }

    private double getMinCostPerHitPoint(List<ProPurchaseOption> landPurchaseOptions) {
        double minCostPerHitPoint = Double.MAX_VALUE;
        for (ProPurchaseOption ppo : landPurchaseOptions) {
            if (!(ppo.getCostPerHitPoint() < minCostPerHitPoint)) continue;
            minCostPerHitPoint = ppo.getCostPerHitPoint();
        }
        return minCostPerHitPoint;
    }

    public ProTerritory getProTerritory(Map<Territory, ProTerritory> moveMap, Territory t) {
        return moveMap.computeIfAbsent(t, k -> new ProTerritory(t, this));
    }

    @Generated
    public boolean isSimulation() {
        return this.isSimulation;
    }

    @Generated
    public double getWinPercentage() {
        return this.winPercentage;
    }

    @Generated
    public double getMinWinPercentage() {
        return this.minWinPercentage;
    }

    @Nullable
    @Generated
    public Territory getMyCapital() {
        return this.myCapital;
    }

    @Generated
    public List<Territory> getMyUnitTerritories() {
        return this.myUnitTerritories;
    }

    @Generated
    public Map<Unit, Territory> getUnitTerritoryMap() {
        return this.unitTerritoryMap;
    }

    @Generated
    public IntegerMap<UnitType> getUnitValueMap() {
        return this.unitValueMap;
    }

    @Nullable
    @Generated
    public ProPurchaseOptionMap getPurchaseOptions() {
        return this.purchaseOptions;
    }

    @Generated
    public Set<Unit> getUnitsToBeConsumed() {
        return this.unitsToBeConsumed;
    }

    @Generated
    public double getMinCostPerHitPoint() {
        return this.minCostPerHitPoint;
    }

    @Generated
    public AbstractProAi getProAi() {
        return this.proAi;
    }

    @Generated
    public GameData getData() {
        return this.data;
    }

    @Generated
    public GamePlayer getPlayer() {
        return this.player;
    }
}
