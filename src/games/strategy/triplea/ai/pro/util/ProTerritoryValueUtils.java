/*
 * Decompiled with CFR 0.152.
 * 
 * Could not load the following classes:
 *  lombok.Generated
 */
package games.strategy.triplea.ai.pro.util;

import games.strategy.engine.data.GameData;
import games.strategy.engine.data.GamePlayer;
import games.strategy.engine.data.Route;
import games.strategy.engine.data.Territory;
import games.strategy.engine.data.Unit;
import games.strategy.engine.data.util.BreadthFirstSearch;
import games.strategy.triplea.ai.fast.ClaudeSelectiveTactics;
import games.strategy.triplea.ai.fast.ClaudeTargetWeights;
import games.strategy.triplea.ai.pro.ProData;
import games.strategy.triplea.ai.pro.util.ProBattleUtils;
import games.strategy.triplea.ai.pro.util.ProMatches;
import games.strategy.triplea.ai.pro.util.ProUtils;
import games.strategy.triplea.attachments.TerritoryAttachment;
import games.strategy.triplea.delegate.Matches;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiPredicate;
import java.util.function.Predicate;
import java.util.function.ToIntFunction;
import org.triplea.java.collections.CollectionUtils;

public final class ProTerritoryValueUtils {
    static final int MIN_FACTORY_CHECK_DISTANCE = 9;

    public static double findTerritoryAttackValue(ProData proData, GamePlayer player, Territory t) {
        int isEnemyFactory = ProMatches.territoryHasInfraFactoryAndIsEnemyLand(player).test(t) ? 1 : 0;
        double value = ClaudeTargetWeights.c0() * (double)TerritoryAttachment.getProduction(t) * (double)(isEnemyFactory + 1);
        if (ProUtils.isNeutralLand(t)) {
            double strength = ProBattleUtils.estimateStrength(t, new ArrayList<Unit>(t.getUnits()), new ArrayList<Unit>(), false);
            double tuvSwing = -(strength / ClaudeTargetWeights.c1()) * proData.getMinCostPerHitPoint();
            value += tuvSwing;
        }
        return value * ClaudeSelectiveTactics.landPressureScale();
    }

    public static Map<Territory, Double> findTerritoryValues(ProData proData, GamePlayer player, List<Territory> territoriesThatCantBeHeld, List<Territory> territoriesToAttack, Set<Territory> territoriesToCheck) {
        double value;
        int maxLandMassSize = ProTerritoryValueUtils.findMaxLandMassSize(player);
        Map<Territory, Double> enemyCapitalsAndFactoriesMap = ProTerritoryValueUtils.findEnemyCapitalsAndFactoriesValue(player, maxLandMassSize, territoriesThatCantBeHeld, territoriesToAttack);
        HashMap<Territory, Double> territoryValueMap = new HashMap<Territory, Double>();
        for (Territory t : territoriesToCheck) {
            if (t.isWater()) continue;
            value = ProTerritoryValueUtils.findLandValue(proData, t, player, maxLandMassSize, enemyCapitalsAndFactoriesMap, territoriesThatCantBeHeld, territoriesToAttack);
            value = ProTerritoryValueUtils.adjustLandTacticalValue(t, value);
            territoryValueMap.put(t, value);
        }
        for (Territory t : territoriesToCheck) {
            if (!t.isWater()) continue;
            value = ProTerritoryValueUtils.findWaterValue(proData, t, player, maxLandMassSize, enemyCapitalsAndFactoriesMap, territoriesThatCantBeHeld, territoriesToAttack, territoryValueMap);
            value = ProTerritoryValueUtils.adjustSeaTacticalValue(t, value);
            territoryValueMap.put(t, value);
        }
        return territoryValueMap;
    }

    public static Map<Territory, Double> findSeaTerritoryValues(GamePlayer player, List<Territory> territoriesThatCantBeHeld, List<Territory> territoriesToCheck) {
        HashMap<Territory, Double> territoryValueMap = new HashMap<Territory, Double>();
        GameData data = player.getData();
        for (Territory t : territoriesToCheck) {
            if (!territoriesThatCantBeHeld.contains(t) && t.isWater() && !data.getMap().getNeighbors(t, Matches.territoryIsWater()).isEmpty()) {
                double nearbySeaProductionValue = 0.0;
                Set<Territory> nearbySeaTerritories = data.getMap().getNeighbors(t, 4, ProMatches.territoryCanMoveSeaUnits(player, true));
                List<Territory> nearbyEnemySeaTerritories = CollectionUtils.getMatches(nearbySeaTerritories, ProMatches.territoryIsEnemyOrCantBeHeld(player, territoriesThatCantBeHeld));
                ProTerritoryValueUtils.calculateTerritoryValueToTargets(t, nearbyEnemySeaTerritories, player, data, TerritoryAttachment::getProduction);
                double nearbyEnemySeaUnitValue = 0.0;
                List<Territory> nearbyEnemySeaUnitTerritories = CollectionUtils.getMatches(nearbySeaTerritories, Matches.territoryHasEnemyUnits(player));
                ProTerritoryValueUtils.calculateTerritoryValueToTargets(t, nearbyEnemySeaUnitTerritories, player, data, targetTerritory -> targetTerritory.getUnitCollection().countMatches(Matches.unitIsEnemyOf(player)));
                double value = ClaudeTargetWeights.c2() * nearbySeaProductionValue + nearbyEnemySeaUnitValue;
                value = ProTerritoryValueUtils.adjustSeaTacticalValue(t, value);
                territoryValueMap.put(t, value);
                continue;
            }
            if (!t.isWater()) continue;
            territoryValueMap.put(t, 0.0);
        }
        return territoryValueMap;
    }

    private static double calculateTerritoryValueToTargets(Territory t, List<Territory> targetTerritories, GamePlayer player, GameData data, ToIntFunction<Territory> toTargetValueFunction) {
        double territoryValue = 0.0;
        for (Territory targetTerritory : targetTerritories) {
            int distance;
            Optional<Route> optionalRoute = data.getMap().getRouteForUnits(t, targetTerritory, ProMatches.territoryCanMoveSeaUnits(player, true), Set.of(), player);
            if (optionalRoute.isEmpty() || (distance = optionalRoute.get().numberOfSteps()) <= 0) continue;
            territoryValue += (double)toTargetValueFunction.applyAsInt(targetTerritory) / Math.pow(ClaudeTargetWeights.c3(), distance);
            territoryValue += (double)targetTerritory.getUnitCollection().countMatches(Matches.unitIsEnemyOf(player)) / Math.pow(ClaudeTargetWeights.c4(), distance);
        }
        return territoryValue;
    }

    static int findMaxLandMassSize(GamePlayer player) {
        GameData data = player.getData();
        Predicate<Territory> cond = ProMatches.territoryCanPotentiallyMoveLandUnits(player);
        HashSet<Territory> visited = new HashSet<Territory>();
        int maxLandMassSize = 1;
        for (Territory t : data.getMap().getTerritories()) {
            if (t.isWater() || visited.contains(t)) continue;
            visited.add(t);
            int[] landMassSize = new int[1];
            new BreadthFirstSearch(t, cond).traverse((territory, distance) -> {
                visited.add(territory);
                landMassSize[0] = landMassSize[0] + 1;
                return true;
            });
            if (landMassSize[0] <= maxLandMassSize) continue;
            maxLandMassSize = landMassSize[0];
        }
        return maxLandMassSize;
    }

    private static Map<Territory, Double> findEnemyCapitalsAndFactoriesValue(GamePlayer player, int maxLandMassSize, List<Territory> territoriesThatCantBeHeld, List<Territory> territoriesToAttack) {
        GameData data = player.getData();
        List<Territory> allTerritories = data.getMap().getTerritories();
        HashSet<Territory> enemyCapitalsAndFactories = new HashSet<Territory>(CollectionUtils.getMatches(allTerritories, ProMatches.territoryHasInfraFactoryAndIsOwnedByPlayersOrCantBeHeld(player, ProUtils.getPotentialEnemyPlayers(player), territoriesThatCantBeHeld)));
        int numPotentialEnemyTerritories = CollectionUtils.countMatches(allTerritories, Matches.isTerritoryOwnedByAnyOf(ProUtils.getPotentialEnemyPlayers(player)));
        if (enemyCapitalsAndFactories.size() * 2 >= numPotentialEnemyTerritories) {
            enemyCapitalsAndFactories.clear();
        }
        enemyCapitalsAndFactories.addAll(ProUtils.getLiveEnemyCapitals(data, player));
        enemyCapitalsAndFactories.removeAll(territoriesToAttack);
        HashMap<Territory, Double> enemyCapitalsAndFactoriesMap = new HashMap<Territory, Double>();
        for (Territory t : enemyCapitalsAndFactories) {
            int factoryProduction = 0;
            if (ProMatches.territoryHasInfraFactoryAndIsLand().test(t)) {
                factoryProduction = TerritoryAttachment.getProduction(t);
            }
            double playerProduction = 0.0;
            if (TerritoryAttachment.get(t).map(TerritoryAttachment::isCapital).orElse(false).booleanValue()) {
                playerProduction = ProUtils.getPlayerProduction(t.getOwner(), data);
            }
            boolean isNeutral = ProUtils.isNeutralLand(t);
            int landMassSize = 1 + data.getMap().getNeighbors(t, 6, ProMatches.territoryCanPotentiallyMoveLandUnits(player)).size();
            double value = Math.sqrt((double)factoryProduction + Math.sqrt(playerProduction)) * ClaudeTargetWeights.c5() / (1.0 + ClaudeTargetWeights.c6() * (isNeutral ? 1.0 : 0.0)) * (double)landMassSize / (double)maxLandMassSize;
            enemyCapitalsAndFactoriesMap.put(t, value);
        }
        return enemyCapitalsAndFactoriesMap;
    }

    private static double findLandValue(ProData proData, Territory t, GamePlayer player, int maxLandMassSize, Map<Territory, Double> enemyCapitalsAndFactoriesMap, List<Territory> territoriesThatCantBeHeld, List<Territory> territoriesToAttack) {
        if (territoriesThatCantBeHeld.contains(t)) {
            return 0.0;
        }
        ArrayList<Double> values = new ArrayList<Double>();
        GameData data = proData.getData();
        Collection<Territory> nearbyEnemyCapitalsAndFactories = ProTerritoryValueUtils.findNearbyEnemyCapitalsAndFactories(t, enemyCapitalsAndFactoriesMap.keySet());
        BiPredicate<Territory, Territory> territoryToNeighborCondition = (t1, t2) -> ProMatches.territoryCanPotentiallyMoveLandUnits(player).test((Territory)t2) && ProMatches.noCanalsBetweenTerritories(player).test((Territory)t1, (Territory)t2);
        for (Territory enemyCapitalOrFactory : nearbyEnemyCapitalsAndFactories) {
            int distance = data.getMap().getDistance(t, enemyCapitalOrFactory, territoryToNeighborCondition);
            if (distance <= 0) continue;
            values.add(enemyCapitalsAndFactoriesMap.get(enemyCapitalOrFactory) / Math.pow(ClaudeTargetWeights.c7(), distance));
        }
        values.sort(Collections.reverseOrder());
        double capitalOrFactoryValue = 0.0;
        for (int i = 0; i < values.size(); ++i) {
            capitalOrFactoryValue += (Double)values.get(i) / Math.pow(ClaudeTargetWeights.c8(), i);
        }
        double nearbyEnemyValue = 0.0;
        Set<Territory> nearbyTerritories = data.getMap().getNeighbors(t, 2, territoryToNeighborCondition);
        List<Territory> nearbyEnemyTerritories = CollectionUtils.getMatches(nearbyTerritories, ProMatches.territoryIsEnemyOrCantBeHeld(player, territoriesThatCantBeHeld));
        nearbyEnemyTerritories.removeAll(territoriesToAttack);
        for (Territory nearbyEnemyTerritory : nearbyEnemyTerritories) {
            int distance = data.getMap().getDistance(t, nearbyEnemyTerritory, territoryToNeighborCondition);
            if (distance <= 0) continue;
            double value = TerritoryAttachment.getProduction(nearbyEnemyTerritory);
            if (ProUtils.isNeutralLand(nearbyEnemyTerritory)) {
                value = ProTerritoryValueUtils.findTerritoryAttackValue(proData, player, nearbyEnemyTerritory) / ClaudeTargetWeights.c9();
            } else if (ProMatches.territoryIsAlliedLandAndHasNoEnemyNeighbors(player).test(nearbyEnemyTerritory)) {
                value *= ClaudeTargetWeights.c10();
            }
            if (!(value > 0.0)) continue;
            nearbyEnemyValue += value / Math.pow(ClaudeTargetWeights.c11(), distance);
        }
        int landMassSize = 1 + data.getMap().getNeighbors(t, 6, territoryToNeighborCondition).size();
        double value = nearbyEnemyValue * (double)landMassSize / (double)maxLandMassSize + capitalOrFactoryValue;
        if (ProMatches.territoryHasInfraFactoryAndIsLand().test(t)) {
            value *= ClaudeTargetWeights.c12();
        }
        return value;
    }

    private static double findWaterValue(ProData proData, Territory t, GamePlayer player, int maxLandMassSize, Map<Territory, Double> enemyCapitalsAndFactoriesMap, List<Territory> territoriesThatCantBeHeld, List<Territory> territoriesToAttack, Map<Territory, Double> territoryValueMap) {
        GameData data = proData.getData();
        if (territoriesThatCantBeHeld.contains(t) || data.getMap().getNeighbors(t, Matches.territoryIsWater()).isEmpty()) {
            return 0.0;
        }
        ArrayList<Double> values = new ArrayList<Double>();
        Collection<Territory> nearbyEnemyCapitalsAndFactories = ProTerritoryValueUtils.findNearbyEnemyCapitalsAndFactories(t, enemyCapitalsAndFactoriesMap.keySet());
        for (Territory enemyCapitalOrFactory : nearbyEnemyCapitalsAndFactories) {
            int distance;
            Optional<Route> optionalRoute = data.getMap().getRouteForUnits(t, enemyCapitalOrFactory, ProMatches.territoryCanMoveSeaUnits(player, true), Set.of(), player);
            if (optionalRoute.isEmpty() || (distance = optionalRoute.get().numberOfSteps()) <= 0) continue;
            values.add(enemyCapitalsAndFactoriesMap.get(enemyCapitalOrFactory) / Math.pow(ClaudeTargetWeights.c13(), distance));
        }
        values.sort(Collections.reverseOrder());
        double capitalOrFactoryValue = 0.0;
        for (int i = 0; i < values.size(); ++i) {
            capitalOrFactoryValue += (Double)values.get(i) / Math.pow(ClaudeTargetWeights.c14(), i);
        }
        double nearbyLandValue = 0.0;
        Set<Territory> nearbyTerritories = data.getMap().getNeighborsIgnoreEnd(t, 3, ProMatches.territoryCanMoveSeaUnits(player, true));
        List<Territory> nearbyLandTerritories = CollectionUtils.getMatches(nearbyTerritories, ProMatches.territoryCanPotentiallyMoveLandUnits(player));
        nearbyLandTerritories.removeAll(territoriesToAttack);
        for (Territory nearbyLandTerritory : nearbyLandTerritories) {
            double value;
            int distance;
            Optional<Route> optionalRoute = data.getMap().getRouteForUnits(t, nearbyLandTerritory, ProMatches.territoryCanMoveSeaUnits(player, true), Set.of(), player);
            if (optionalRoute.isEmpty() || (distance = optionalRoute.get().numberOfSteps()) <= 0 || distance > 3) continue;
            if (ProMatches.territoryIsEnemyOrCantBeHeld(player, territoriesThatCantBeHeld).test(nearbyLandTerritory)) {
                value = TerritoryAttachment.getProduction(nearbyLandTerritory);
                if (ProUtils.isNeutralLand(nearbyLandTerritory)) {
                    value = ProTerritoryValueUtils.findTerritoryAttackValue(proData, player, nearbyLandTerritory);
                }
                nearbyLandValue += value;
            }
            if (!territoryValueMap.containsKey(nearbyLandTerritory)) {
                value = ProTerritoryValueUtils.findLandValue(proData, nearbyLandTerritory, player, maxLandMassSize, enemyCapitalsAndFactoriesMap, territoriesThatCantBeHeld, territoriesToAttack);
                territoryValueMap.put(nearbyLandTerritory, value);
            }
            nearbyLandValue += territoryValueMap.get(nearbyLandTerritory).doubleValue();
        }
        double value = capitalOrFactoryValue / ClaudeTargetWeights.c15() + nearbyLandValue / ClaudeTargetWeights.c16();
        return value * ClaudeSelectiveTactics.seaPressureScale();
    }

    private static double adjustLandTacticalValue(Territory territory, double value) {
        if (ClaudeSelectiveTactics.isLandFrontline(territory)) {
            return value * 1.25;
        }
        if (ClaudeSelectiveTactics.isLandReinforcement(territory)) {
            return value * 1.1;
        }
        if (ClaudeSelectiveTactics.isLandSupply(territory)) {
            return value * 0.9;
        }
        return value;
    }

    private static double adjustSeaTacticalValue(Territory territory, double value) {
        if (ClaudeSelectiveTactics.isSeaFrontline(territory)) {
            return value * 1.2;
        }
        if (ClaudeSelectiveTactics.isSeaSupply(territory)) {
            return value * 0.9;
        }
        return value;
    }

    static Collection<Territory> findNearbyEnemyCapitalsAndFactories(Territory startTerritory, final Set<Territory> enemyCapitalsAndFactories) {
        final HashSet<Territory> found = new HashSet<Territory>();
        new BreadthFirstSearch(startTerritory).traverse(new BreadthFirstSearch.Visitor(){
            int currentDistance = -1;

            @Override
            public boolean visit(Territory territory, int distance) {
                if (enemyCapitalsAndFactories.contains(territory)) {
                    found.add(territory);
                }
                if (distance != this.currentDistance) {
                    this.currentDistance = distance;
                    return this.shouldContinueSearch();
                }
                return true;
            }

            public boolean shouldContinueSearch() {
                return this.currentDistance <= 9 || found.isEmpty();
            }
        });
        return found;
    }

    private ProTerritoryValueUtils() {
        throw new UnsupportedOperationException("This is a utility class and cannot be instantiated");
    }
}
