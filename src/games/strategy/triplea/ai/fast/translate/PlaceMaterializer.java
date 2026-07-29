package games.strategy.triplea.ai.fast.translate;

import games.strategy.engine.data.GamePlayer;
import games.strategy.engine.data.GameState;
import games.strategy.engine.data.Territory;
import games.strategy.engine.data.Unit;
import games.strategy.triplea.ai.fast.ClaudeBrain;
import games.strategy.triplea.delegate.data.PlaceableUnits;
import games.strategy.triplea.delegate.remote.IAbstractPlaceDelegate;
import games.strategy.triplea.delegate.remote.IAbstractPlaceDelegate.BidMode;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * Places the player's purchased-but-undeployed units onto owned land territories that can produce.
 * The engine's {@link IAbstractPlaceDelegate#getPlaceableUnits} is the authority on where each unit
 * may legally go (capacity, original-owner rules, air-can't-land-on-water, etc.), so this class just
 * offers the pool territory-by-territory and places whatever the delegate reports as placeable,
 * shrinking the pool as it goes. Anything that can't be placed anywhere is simply left unplaced —
 * never a crash. Placement of a specific unit mix at specific territories is not optimized here; M4
 * only needs purchased units to reach the board so training games spend PUs sensibly.
 */
public final class PlaceMaterializer {
    public void place(IAbstractPlaceDelegate delegate, GameState state, GamePlayer player, boolean bid) {
        List<Unit> pool = new ArrayList<>(player.getUnitCollection().getUnits());
        int wanted = pool.size();
        if (wanted == 0) {
            return;
        }
        BidMode mode = bid ? BidMode.BID : BidMode.NOT_BID;
        int placed = 0;
        int sites = 0;
        try {
            for (Territory t : state.getMap().getTerritories()) {
                if (pool.isEmpty()) {
                    break;
                }
                if (t.isWater() || !player.equals(t.getOwner())) {
                    continue;
                }
                int n = placeAt(delegate, t, pool, mode);
                if (n > 0) {
                    placed += n;
                    sites++;
                }
            }
        } catch (RuntimeException e) {
            ClaudeBrain.logError("place", e);
        }
        ClaudeBrain.log(
                String.format(
                        "place: %s placed=%d/%d sites=%d unplaced=%d",
                        player.getName(), placed, wanted, sites, pool.size()));
    }

    /** Places as many pooled units as {@code t} accepts; returns how many were placed there. */
    private static int placeAt(IAbstractPlaceDelegate delegate, Territory t, List<Unit> pool, BidMode mode) {
        PlaceableUnits placeable = delegate.getPlaceableUnits(pool, t);
        if (placeable.isError()) {
            return 0;
        }
        Collection<Unit> units = placeable.getUnits();
        if (units.isEmpty()) {
            return 0;
        }
        int max = placeable.getMaxUnits(); // -1 == unlimited
        List<Unit> toPlace = new ArrayList<>();
        for (Unit u : units) {
            if (max >= 0 && toPlace.size() >= max) {
                break;
            }
            toPlace.add(u);
        }
        if (toPlace.isEmpty()) {
            return 0;
        }
        Optional<String> error = delegate.placeUnits(toPlace, t, mode);
        if (error.isPresent()) {
            ClaudeBrain.log(String.format("place rejected: %d unit(s) at %s: %s", toPlace.size(), t.getName(), error.get()));
            return 0;
        }
        pool.removeAll(toPlace);
        return toPlace.size();
    }
}
