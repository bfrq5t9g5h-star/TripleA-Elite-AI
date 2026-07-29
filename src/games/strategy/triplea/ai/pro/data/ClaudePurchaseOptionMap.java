/*
 * Decompiled with CFR 0.152.
 */
package games.strategy.triplea.ai.pro.data;

import games.strategy.engine.data.GameData;
import games.strategy.engine.data.GamePlayer;
import games.strategy.triplea.ai.fast.ClaudeBrain;
import games.strategy.triplea.ai.fast.ClaudeSelectiveTactics;
import games.strategy.triplea.ai.pro.data.ClaudePurchaseOption;
import games.strategy.triplea.ai.pro.data.ProPurchaseOption;
import games.strategy.triplea.ai.pro.data.ProPurchaseOptionMap;
import java.util.ArrayList;
import java.util.List;

public class ClaudePurchaseOptionMap
extends ProPurchaseOptionMap {
    private final GamePlayer player;
    private final GameData data;
    private final ClaudeBrain brain;
    private final String power;

    public ClaudePurchaseOptionMap(GamePlayer gamePlayer, GameData gameData, ClaudeBrain claudeBrain, String string) {
        super(gamePlayer, gameData);
        this.player = gamePlayer;
        this.data = gameData;
        this.brain = claudeBrain;
        this.power = string;
    }

    private List weighted(String string, List list, int n) {
        try {
            double d = this.brain.purchaseWeight(this.power, n);
            d *= this.tacticalPurchaseScale(string);
            ArrayList<ClaudePurchaseOption> arrayList = new ArrayList<ClaudePurchaseOption>();
            for (Object e : list) {
                ProPurchaseOption proPurchaseOption = (ProPurchaseOption)e;
                arrayList.add(new ClaudePurchaseOption(proPurchaseOption.getProductionRule(), proPurchaseOption.getUnitType(), this.player, this.data, d));
            }
            return arrayList;
        }
        catch (RuntimeException runtimeException) {
            ClaudeBrain.logError("ClaudePurchaseOptionMap." + string, runtimeException);
            return list;
        }
    }

    public List getLandFodderOptions() {
        return this.weighted("fodder", super.getLandFodderOptions(), 0);
    }

    public List getLandAttackOptions() {
        return this.weighted("attack", super.getLandAttackOptions(), 1);
    }

    public List getLandDefenseOptions() {
        return this.weighted("defense", super.getLandDefenseOptions(), 2);
    }

    public List getAirOptions() {
        return this.weighted("air", super.getAirOptions(), 3);
    }

    public List getSeaDefenseOptions() {
        return this.weighted("seaDefense", super.getSeaDefenseOptions(), 4);
    }

    public List getSeaTransportOptions() {
        return this.weighted("transport", super.getSeaTransportOptions(), 5);
    }

    public List getAaOptions() {
        return this.weighted("aa", super.getAaOptions(), 6);
    }

    public List getLandZeroMoveOptions() {
        return this.weighted("zeroMove", super.getLandZeroMoveOptions(), 7);
    }

    private double tacticalPurchaseScale(String category) {
        if ("seaDefense".equals(category) || "transport".equals(category)) {
            return ClaudeSelectiveTactics.seaPressureScale();
        }
        return ClaudeSelectiveTactics.landPressureScale();
    }
}
