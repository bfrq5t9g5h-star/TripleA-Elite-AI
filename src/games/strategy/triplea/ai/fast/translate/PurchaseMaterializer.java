package games.strategy.triplea.ai.fast.translate;

import games.strategy.engine.data.ProductionRule;
import games.strategy.triplea.ai.fast.ClaudeBrain;
import games.strategy.triplea.ai.fast.purchase.PurchasePlanner;
import games.strategy.triplea.delegate.remote.IPurchaseDelegate;

import org.triplea.java.collections.IntegerMap;

/**
 * Submits a {@link PurchasePlanner.Plan} through {@link IPurchaseDelegate}. The delegate's
 * {@code purchase} returns a non-null {@link String} on rejection (the ground-truth legality check),
 * which we log rather than throw on — a rejected purchase just means no units this turn, never a
 * crash.
 */
public final class PurchaseMaterializer {
    public void submit(PurchasePlanner.Plan plan, IPurchaseDelegate delegate) {
        IntegerMap<ProductionRule> rules = plan.rules;
        if (rules == null || rules.isEmpty()) {
            return;
        }
        try {
            String error = delegate.purchase(rules);
            if (error != null && !error.isEmpty()) {
                ClaudeBrain.log("purchase rejected: " + error);
            }
        } catch (RuntimeException e) {
            ClaudeBrain.logError("purchase", e);
        }
    }
}
