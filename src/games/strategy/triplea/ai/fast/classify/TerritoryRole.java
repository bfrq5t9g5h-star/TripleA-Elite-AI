package games.strategy.triplea.ai.fast.classify;

/**
 * Role(s) a territory plays for a given viewing power this turn. A territory can hold more than
 * one role (e.g. a coastal factory territory can be both REINFORCEMENT and FRONT_LAND), computed
 * fresh every turn by {@link FrontClassifier} since fronts move as the war progresses.
 */
public enum TerritoryRole {
    FRONT_LAND,
    FRONT_SEA,
    REINFORCEMENT,
    SUPPLY,
    AMPHIBIOUS_LANE
}
