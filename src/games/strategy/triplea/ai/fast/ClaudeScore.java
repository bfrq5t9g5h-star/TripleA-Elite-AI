/*
 * Decompiled with CFR 0.152.
 */
package games.strategy.triplea.ai.fast;

import games.strategy.engine.data.GameData;
import games.strategy.engine.data.GamePlayer;
import games.strategy.engine.data.RelationshipTracker;
import games.strategy.engine.data.ResourceCollection;
import games.strategy.engine.data.Territory;
import games.strategy.engine.data.Unit;
import games.strategy.engine.data.UnitType;
import games.strategy.triplea.ai.fast.ClaudeBrain;
import games.strategy.triplea.attachments.TerritoryAttachment;
import games.strategy.triplea.util.TuvUtils;
import java.util.Collections;
import java.util.Map;
import java.util.Optional;
import org.triplea.java.collections.IntegerMap;

final class ClaudeScore {
    private ClaudeScore() {
    }

    static double compute(GameData gameData, GamePlayer gamePlayer) {
        try {
            RelationshipTracker relationshipTracker = gameData.getRelationshipTracker();
            Map<GamePlayer, Map<UnitType, ResourceCollection>> map = TuvUtils.getResourceCostsForTuv(gameData, false);
            double d = 0.0;
            double d2 = 0.0;
            double d3 = 0.0;
            double d4 = 0.0;
            double d5 = 0.0;
            double d6 = 0.0;
            for (Territory territory : gameData.getMap().getTerritories()) {
                Object object;
                Territory territory2 = territory;
                GamePlayer gamePlayer2 = territory2.getOwner();
                if (gamePlayer2 != null && !gamePlayer2.isNull() && !territory2.isWater()) {
                    int n = Math.max(0, TerritoryAttachment.getProduction(territory2));
                    int n2 = 0;
                    object = TerritoryAttachment.get(territory2);
                    if (((Optional)object).isPresent()) {
                        n2 = ((TerritoryAttachment)((Optional)object).get()).getVictoryCity();
                    }
                    d4 += (double)n;
                    d6 += (double)n2;
                    if (relationshipTracker.isAllied(gamePlayer2, gamePlayer)) {
                        d3 += (double)n;
                        d5 += (double)n2;
                    }
                }
                for (Unit unit : territory2.getUnitCollection().getUnits()) {
                    object = unit;
                    GamePlayer gamePlayer3 = ((Unit)object).getOwner();
                    if (gamePlayer3 == null || gamePlayer3.isNull()) continue;
                    Map<UnitType, ResourceCollection> map2 = map.get(gamePlayer3);
                    int n = map2 instanceof IntegerMap ? TuvUtils.getTuv(Collections.singletonList(object), (IntegerMap)((Object)map2)) : 1;
                    d2 += (double)n;
                    if (!relationshipTracker.isAllied(gamePlayer3, gamePlayer)) continue;
                    d += (double)n;
                }
            }
            double d7 = d2 > 0.0 ? d / d2 : 0.5;
            double d8 = d4 > 0.0 ? d3 / d4 : 0.5;
            double d9 = d6 > 0.0 ? d5 / d6 : 0.5;
            return 0.55 * d7 + 0.3 * d8 + 0.15 * d9;
        }
        catch (RuntimeException runtimeException) {
            ClaudeBrain.logError("ClaudeScore.compute", runtimeException);
            return Double.NaN;
        }
    }
}
