/*
 * Decompiled with CFR 0.152.
 */
package games.strategy.triplea.ai.fast;

import games.strategy.engine.data.GameData;
import games.strategy.engine.data.GamePlayer;
import games.strategy.triplea.ai.fast.ClaudeBrain;
import games.strategy.triplea.ai.fast.ClaudeSelectiveTactics;
import games.strategy.triplea.ai.fast.FastAi;
import games.strategy.triplea.ai.pro.ProData;
import games.strategy.triplea.ai.pro.data.ClaudePurchaseOptionMap;
import games.strategy.triplea.ai.pro.data.ProPurchaseOptionMap;

public class ClaudeProData
extends ProData {
    private FastAi owner;
    private ClaudeBrain brain;
    private ClaudePurchaseOptionMap wrappedOptions;
    private ProPurchaseOptionMap wrappedSource;

    void bind(FastAi fastAi, ClaudeBrain claudeBrain) {
        this.owner = fastAi;
        this.brain = claudeBrain;
    }

    private String powerName() {
        if (this.owner == null) {
            return null;
        }
        GamePlayer gamePlayer = this.owner.getGamePlayer();
        return gamePlayer == null ? null : gamePlayer.getName();
    }

    private int round() {
        try {
            GameData gameData = this.getData();
            return gameData == null ? 1 : gameData.getSequence().getRound();
        }
        catch (RuntimeException runtimeException) {
            return 1;
        }
    }

    @Override
    public double getWinPercentage() {
        try {
            String string = this.powerName();
            if (this.brain != null && string != null) {
                return this.brain.winPercentage(string, this.round()) + ClaudeSelectiveTactics.winPctOffset();
            }
        }
        catch (RuntimeException runtimeException) {
            ClaudeBrain.logError("getWinPercentage", runtimeException);
        }
        return super.getWinPercentage();
    }

    @Override
    public double getMinWinPercentage() {
        try {
            String string = this.powerName();
            if (this.brain != null && string != null) {
                return this.brain.minWinPercentage(string, this.round()) + ClaudeSelectiveTactics.minWinPctOffset();
            }
        }
        catch (RuntimeException runtimeException) {
            ClaudeBrain.logError("getMinWinPercentage", runtimeException);
        }
        return super.getMinWinPercentage();
    }

    @Override
    public ProPurchaseOptionMap getPurchaseOptions() {
        ProPurchaseOptionMap proPurchaseOptionMap = super.getPurchaseOptions();
        try {
            String string = this.powerName();
            GamePlayer gamePlayer = this.getPlayer();
            GameData gameData = this.getData();
            if (this.brain == null || string == null || gamePlayer == null || gameData == null || proPurchaseOptionMap == null) {
                return proPurchaseOptionMap;
            }
            if (this.wrappedOptions == null || this.wrappedSource != proPurchaseOptionMap) {
                this.wrappedOptions = new ClaudePurchaseOptionMap(gamePlayer, gameData, this.brain, string);
                this.wrappedSource = proPurchaseOptionMap;
            }
            return this.wrappedOptions;
        }
        catch (RuntimeException runtimeException) {
            ClaudeBrain.logError("getPurchaseOptions", runtimeException);
            return proPurchaseOptionMap;
        }
    }
}
