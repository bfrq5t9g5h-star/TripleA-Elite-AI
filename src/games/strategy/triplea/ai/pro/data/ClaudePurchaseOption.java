/*
 * Decompiled with CFR 0.152.
 */
package games.strategy.triplea.ai.pro.data;

import games.strategy.engine.data.GameData;
import games.strategy.engine.data.GamePlayer;
import games.strategy.engine.data.ProductionRule;
import games.strategy.engine.data.UnitType;
import games.strategy.triplea.ai.pro.data.ProPurchaseOption;
import java.util.List;

public class ClaudePurchaseOption
extends ProPurchaseOption {
    private final double weight;

    ClaudePurchaseOption(ProductionRule productionRule, UnitType unitType, GamePlayer gamePlayer, GameData gameData, double d) {
        super(productionRule, unitType, gamePlayer, gameData);
        this.weight = d;
    }

    public double getFodderEfficiency(int n, GameData gameData, List list, List list2) {
        return super.getFodderEfficiency(n, gameData, list, list2) * this.weight;
    }

    public double getAttackEfficiency(int n, GameData gameData, List list, List list2) {
        return super.getAttackEfficiency(n, gameData, list, list2) * this.weight;
    }

    public double getDefenseEfficiency(int n, GameData gameData, List list, List list2) {
        return super.getDefenseEfficiency(n, gameData, list, list2) * this.weight;
    }

    public double getSeaDefenseEfficiency(GameData gameData, List list, List list2, boolean bl, int n, int n2) {
        return super.getSeaDefenseEfficiency(gameData, list, list2, bl, n, n2) * this.weight;
    }

    public double getAmphibEfficiency(GameData gameData, List list, List list2) {
        return super.getAmphibEfficiency(gameData, list, list2) * this.weight;
    }

    @Override
    public double getTransportEfficiencyRatio() {
        return super.getTransportEfficiencyRatio() * this.weight;
    }
}
