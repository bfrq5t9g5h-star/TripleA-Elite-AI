package games.strategy.triplea.ai.fast;

import games.strategy.engine.data.GameData;
import games.strategy.engine.data.GamePlayer;
import games.strategy.engine.data.RelationshipTracker;
import games.strategy.engine.data.Territory;
import games.strategy.engine.data.Unit;
import games.strategy.triplea.delegate.Matches;
import java.util.HashSet;
import java.util.Set;

/**
 * Thread-local tactical context inspired by dlsAI's selective move framing.
 *
 * <p>It classifies owned territories into front-line / reinforcement / supply buckets for both land
 * and naval theaters and exposes lightweight value multipliers that bias target selection toward
 * pressure points. This keeps behavior testable on full Global 1940 while preserving a paper-like
 * tactical decomposition.
 */
public final class ClaudeSelectiveTactics {
    private static final ThreadLocal<Context> ACTIVE = new ThreadLocal<>();

    private ClaudeSelectiveTactics() {}

    public static void enter(GameData data, GamePlayer player) {
        ACTIVE.set(new Context(data, player));
    }

    public static void exit() {
        ACTIVE.remove();
    }

    public static boolean isLandFrontline(Territory territory) {
        Context context = ACTIVE.get();
        return context != null && context.landFronts.contains(territory);
    }

    public static boolean isLandReinforcement(Territory territory) {
        Context context = ACTIVE.get();
        return context != null && context.landReinforcements.contains(territory);
    }

    public static boolean isLandSupply(Territory territory) {
        Context context = ACTIVE.get();
        return context != null && context.landSupply.contains(territory);
    }

    public static boolean isSeaFrontline(Territory territory) {
        Context context = ACTIVE.get();
        return context != null && context.seaFronts.contains(territory);
    }

    public static boolean isSeaSupply(Territory territory) {
        Context context = ACTIVE.get();
        return context != null && context.seaSupply.contains(territory);
    }

    public static double landPressureScale() {
        Context context = ACTIVE.get();
        if (context == null) {
            return 1.0;
        }
        return context.landFronts.isEmpty() ? 0.95 : 1.1;
    }

    public static double seaPressureScale() {
        Context context = ACTIVE.get();
        if (context == null) {
            return 1.0;
        }
        return context.seaFronts.isEmpty() ? 0.95 : 1.1;
    }

    public static double winPctOffset() {
        Context context = ACTIVE.get();
        if (context == null) {
            return 0.0;
        }
        if (!context.landFronts.isEmpty() || !context.seaFronts.isEmpty()) {
            return -2.5;
        }
        return 1.5;
    }

    public static double minWinPctOffset() {
        return ClaudeSelectiveTactics.winPctOffset();
    }

    private static final class Context {
        private final Set<Territory> landFronts = new HashSet<>();
        private final Set<Territory> landReinforcements = new HashSet<>();
        private final Set<Territory> landSupply = new HashSet<>();
        private final Set<Territory> seaFronts = new HashSet<>();
        private final Set<Territory> seaSupply = new HashSet<>();

        private Context(GameData data, GamePlayer player) {
            RelationshipTracker relationships = data.getRelationshipTracker();
            for (Territory territory : data.getMap().getTerritories()) {
                if (!isOwnedByAlliance(territory, player, relationships)) {
                    continue;
                }
                if (territory.isWater()) {
                    if (!hasAllianceUnits(territory, player, relationships)) {
                        continue;
                    }
                    if (isSeaFront(data, territory, player, relationships)) {
                        seaFronts.add(territory);
                    } else {
                        seaSupply.add(territory);
                    }
                    continue;
                }

                boolean hasFactory = territory.getUnitCollection().countMatches(Matches.unitCanProduceUnits()) > 0;
                boolean hasUnits = hasAllianceUnits(territory, player, relationships);
                if (hasUnits && isLandFront(data, territory, player, relationships)) {
                    landFronts.add(territory);
                } else if (hasFactory) {
                    landReinforcements.add(territory);
                } else if (hasUnits) {
                    landSupply.add(territory);
                }
            }
        }

        private static boolean isOwnedByAlliance(Territory territory, GamePlayer player, RelationshipTracker relationships) {
            GamePlayer owner = territory.getOwner();
            return owner != null && !owner.isNull() && relationships.isAllied(owner, player);
        }

        private static boolean hasAllianceUnits(Territory territory, GamePlayer player, RelationshipTracker relationships) {
            for (Unit unit : territory.getUnitCollection().getUnits()) {
                GamePlayer owner = unit.getOwner();
                if (owner != null && !owner.isNull() && relationships.isAllied(owner, player)) {
                    return true;
                }
            }
            return false;
        }

        private static boolean isLandFront(GameData data, Territory territory, GamePlayer player, RelationshipTracker relationships) {
            for (Territory neighbor : data.getMap().getNeighbors(territory)) {
                if (!neighbor.isWater() && isEnemyOwned(neighbor, player, relationships)) {
                    return true;
                }
            }
            return false;
        }

        private static boolean isSeaFront(GameData data, Territory territory, GamePlayer player, RelationshipTracker relationships) {
            for (Territory neighbor : data.getMap().getNeighbors(territory)) {
                if (neighbor.isWater()) {
                    if (hasEnemyUnits(neighbor, player, relationships)) {
                        return true;
                    }
                    continue;
                }
                if (isEnemyOwned(neighbor, player, relationships)) {
                    return true;
                }
            }
            return false;
        }

        private static boolean hasEnemyUnits(Territory territory, GamePlayer player, RelationshipTracker relationships) {
            for (Unit unit : territory.getUnitCollection().getUnits()) {
                GamePlayer owner = unit.getOwner();
                if (owner != null && !owner.isNull() && relationships.isAtWar(owner, player)) {
                    return true;
                }
            }
            return false;
        }

        private static boolean isEnemyOwned(Territory territory, GamePlayer player, RelationshipTracker relationships) {
            GamePlayer owner = territory.getOwner();
            return owner != null && !owner.isNull() && relationships.isAtWar(owner, player);
        }
    }
}
