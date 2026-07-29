package claudetrainer;

import games.strategy.engine.chat.Chat;
import games.strategy.engine.data.GameData;
import games.strategy.engine.data.GamePlayer;
import games.strategy.engine.framework.AutoSaveFileUtils;
import games.strategy.engine.framework.GameShutdownRegistry;
import games.strategy.engine.framework.HeadlessAutoSaveFileUtils;
import games.strategy.engine.framework.IGame;
import games.strategy.engine.framework.LocalPlayers;
import games.strategy.engine.framework.ServerGame;
import games.strategy.engine.framework.startup.WatcherThreadMessaging;
import games.strategy.engine.framework.startup.launcher.LaunchAction;
import games.strategy.engine.framework.startup.launcher.LocalLauncher;
import games.strategy.engine.framework.startup.launcher.local.PlayerCountrySelection;
import games.strategy.engine.framework.startup.mc.HeadedPlayerTypes;
import games.strategy.engine.framework.startup.mc.IServerStartupRemote;
import games.strategy.engine.framework.startup.mc.ServerConnectionProps;
import games.strategy.engine.framework.startup.mc.ServerModel;
import games.strategy.engine.framework.startup.ui.PlayerTypes;
import games.strategy.engine.player.Player;
import games.strategy.engine.framework.startup.ui.panels.main.game.selector.GameSelectorModel;
import games.strategy.net.Messengers;
import games.strategy.net.websocket.ClientNetworkBridge;
import games.strategy.triplea.ResourceLoader;
import games.strategy.triplea.settings.ClientSetting;
import games.strategy.triplea.ui.display.HeadlessDisplay;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.triplea.game.chat.ChatModel;
import org.triplea.sound.HeadlessSoundChannel;

/**
 * Headless self-play trainer for the Claude Learning AI. One JVM plays one game: the Claude AI
 * takes one side (axis or allies, chosen at random) versus a random Hard+/Hard/Easy mix.
 *
 * <p>End-of-game learning is persisted via {@link GameShutdownRegistry#runShutdownActions()},
 * which fires each FastAi's registered shutdown action (finishLearning -> ClaudeBrain.finishGame).
 * The engine's headless launch path never populates a ServerGame handle back to the launch action,
 * so the game is monitored by reading the round counter directly and ended at the round/time cap.
 */
public final class ClaudeTrainer {
    private static final Random RNG = new Random();

    private ClaudeTrainer() {}

    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            System.err.println("usage: ClaudeTrainer <map-xml> [maxRounds] [maxMinutes]");
            System.exit(2);
        }
        Path mapXml = Paths.get(args[0]);
        int maxRounds = args.length > 1 ? Integer.parseInt(args[1]) : 12;
        int maxMinutes = args.length > 2 ? Integer.parseInt(args[2]) : 150;

        ClientSetting.initialize();
        try {
            ClientSetting.aiMovePauseDuration.setValue(0);
            ClientSetting.aiCombatStepPauseDuration.setValue(0);
            ClientSetting.flush();
        } catch (RuntimeException e) {
            System.err.println("warn: could not zero AI pause: " + e);
        }

        GameSelectorModel gameSelectorModel = new GameSelectorModel();
        if (!gameSelectorModel.loadMap(mapXml)) {
            System.err.println("FATAL: could not load map " + mapXml);
            System.exit(3);
        }
        GameData gameData = gameSelectorModel.getGameData();
        enableLowLuck(gameData);

        boolean claudeIsAxis = RNG.nextBoolean();
        Collection<PlayerTypes.Type> builtIn = PlayerTypes.getBuiltInPlayerTypes();
        PlayerTypes.Type claude = byLabel(builtIn, "Claude Learning (AI)");
        PlayerTypes.Type hardPlus = byLabel(builtIn, "Hard+ (AI)");
        PlayerTypes.Type hard = byLabel(builtIn, "Hard (AI)");
        PlayerTypes.Type easy = byLabel(builtIn, "Easy (AI)");
        if (claude == null || hard == null) {
            System.err.println("FATAL: required player types missing");
            System.exit(4);
        }

        Set<String> axis = Set.of("Germans", "Japanese", "Italians");
        Set<String> allies = Set.of("Russians", "Americans", "Chinese", "British", "UK_Pacific", "ANZAC", "French", "Dutch");
        ArrayList<PlayerCountrySelection> selections = new ArrayList<>();
        StringBuilder lineup = new StringBuilder();
        for (GamePlayer gp : gameData.getPlayerList().getPlayers()) {
            final GamePlayer player = gp;
            boolean isAxis = axis.contains(player.getName());
            boolean isAllies = allies.contains(player.getName());
            final PlayerTypes.Type type =
                (!isAxis && !isAllies) ? HeadedPlayerTypes.DOES_NOTHING_PLAYER
                : (isAxis == claudeIsAxis ? claude : randomOpponent(hardPlus, hard, easy));
            lineup.append(player.getName()).append('=').append(type.getLabel()).append(' ');
            selections.add(new PlayerCountrySelection() {
                @Override
                public String getPlayerName() {
                    return player.getName();
                }

                @Override
                public PlayerTypes.Type getPlayerType() {
                    return type;
                }

                @Override
                public boolean isPlayerEnabled() {
                    return true;
                }
            });
        }
        System.out.println("[trainer] claudeSide=" + (claudeIsAxis ? "AXIS" : "ALLIES") + " lineup: " + lineup);

        TrainerLaunchAction action = new TrainerLaunchAction(mapXml);
        LocalLauncher launcher = LocalLauncher.create(gameSelectorModel, selections, null, action);

        Thread launchThread = new Thread(() -> {
            try {
                launcher.launch();
            } catch (Throwable t) {
                System.err.println("[trainer] launch error: " + t);
                t.printStackTrace();
                action.launchFailed = true;
                action.gameOver.countDown();
            }
        }, "trainer-launch");
        launchThread.start();

        long capTime = System.currentTimeMillis() + (long) maxMinutes * 60_000L;
        boolean capped = false;
        while (!action.gameOver.await(5, TimeUnit.SECONDS)) {
            if (action.launchFailed) {
                System.err.println("[trainer] launch failed - aborting");
                break;
            }
            int round = safeRound(gameData);
            boolean timeUp = System.currentTimeMillis() > capTime;
            if (round > maxRounds || timeUp) {
                System.out.println("[trainer] cap reached (round=" + round + ", timeUp=" + timeUp + ") - ending game");
                capped = true;
                break;
            }
        }

        int finalRound = safeRound(gameData);
        System.out.println("[trainer] ending. finalRound=" + finalRound + " capped=" + capped);

        // Persist end-of-game learning for every Claude AI in this game. This fires each
        // FastAi.onShutdown -> finishLearning -> ClaudeBrain.finishGame. It is idempotent:
        // if the game ended naturally the engine already ran these and the finished guards no-op.
        try {
            GameShutdownRegistry.runShutdownActions();
        } catch (Throwable t) {
            System.err.println("[trainer] runShutdownActions error: " + t);
            t.printStackTrace();
        }

        // Let the weight/experience file writes flush, then hard-halt so any lingering engine
        // threads (battle calculator pools, the still-running game thread) cannot stall exit.
        try {
            Thread.sleep(2000);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
        Runtime.getRuntime().halt(0);
    }

    /**
     * Turns on Low Luck (and its AA/tech/bombing variants) for the training game. TripleA's Low
     * Luck mode resolves combat via a batched-hits-plus-remainder algorithm instead of per-unit
     * dice, pushing real outcomes much closer to expected value. That makes the Claude AI's
     * internal deterministic combat model (used only for search/evaluation, never authoritative) a
     * materially better predictor of what the engine will actually do, and lowers the variance the
     * ES trainer's end-of-game fitness signal has to average over. Editable per-game property, set
     * here before launch since the map's own default is off.
     */
    private static void enableLowLuck(GameData gameData) {
        try {
            var properties = gameData.getProperties();
            properties.set("Low Luck", Boolean.TRUE);
            properties.set("Low Luck for AntiAircraft", Boolean.TRUE);
            properties.set("Low Luck for Technology", Boolean.TRUE);
            properties.set("Low Luck for Bombing and Territory Damage", Boolean.TRUE);
            System.out.println("[trainer] enabled Low Luck game properties");
        } catch (RuntimeException e) {
            System.err.println("[trainer] warn: could not enable Low Luck: " + e);
        }
    }

    private static int safeRound(GameData gameData) {
        try {
            return gameData.getSequence().getRound();
        } catch (RuntimeException e) {
            return 0;
        }
    }

    private static PlayerTypes.Type byLabel(Collection<PlayerTypes.Type> types, String label) {
        for (PlayerTypes.Type t : types) {
            if (label.equals(t.getLabel())) {
                return t;
            }
        }
        return null;
    }

    private static PlayerTypes.Type randomOpponent(PlayerTypes.Type hardPlus, PlayerTypes.Type hard, PlayerTypes.Type easy) {
        double r = RNG.nextDouble();
        if (hardPlus != null && r < 0.5) {
            return hardPlus;
        }
        if (easy != null && r >= 0.9) {
            return easy;
        }
        return hard;
    }

    static final class TrainerLaunchAction implements LaunchAction {
        final CountDownLatch gameOver = new CountDownLatch(1);
        volatile ServerGame serverGame;
        volatile boolean launchFailed;
        private final Path mapXml;

        TrainerLaunchAction(Path mapXml) {
            this.mapXml = mapXml;
        }

        @Override
        public void handleGameInterruption(GameSelectorModel gameSelectorModel, ServerModel serverModel) {}

        @Override
        public void onGameInterrupt() {
            this.gameOver.countDown();
        }

        @Override
        public void onEnd(String message) {
            System.out.println("[trainer] game end: " + message);
            this.gameOver.countDown();
        }

        @Override
        public Collection<PlayerTypes.Type> getPlayerTypes() {
            ArrayList<PlayerTypes.Type> types = new ArrayList<>(PlayerTypes.getBuiltInPlayerTypes());
            types.add(HeadedPlayerTypes.DOES_NOTHING_PLAYER);
            return types;
        }

        @Override
        public void startGame(LocalPlayers localPlayers, IGame game, Set<Player> players, Chat chat) {
            game.setDisplay(new HeadlessDisplay());
            game.setSoundChannel(new HeadlessSoundChannel());
            try {
                Path mapDir = this.mapXml.getParent();
                Path mapRoot = mapDir.getParent();
                Path repoRoot = mapRoot.getParent();
                ArrayList<Path> roots = new ArrayList<>();
                roots.add(mapRoot);
                roots.add(repoRoot);
                game.setResourceLoader(new ResourceLoader(roots));
            } catch (RuntimeException e) {
                System.err.println("[trainer] could not set ResourceLoader: " + e);
            }
        }

        @Override
        public Path getAutoSaveFile() {
            return new HeadlessAutoSaveFileUtils().getHeadlessAutoSaveFile();
        }

        @Override
        public void onLaunch(ServerGame serverGame) {
            this.serverGame = serverGame;
            try {
                serverGame.setDelegateAutosavesEnabled(false);
            } catch (RuntimeException ignored) {
                // best effort
            }
        }

        @Override
        public AutoSaveFileUtils getAutoSaveFileUtils() {
            return new HeadlessAutoSaveFileUtils();
        }

        @Override
        public ChatModel createChatModel(String chatName, Messengers messengers, ClientNetworkBridge clientNetworkBridge) {
            return null;
        }

        @Override
        public boolean shouldMinimizeExpensiveAiUse() {
            return false;
        }

        @Override
        public WatcherThreadMessaging createThreadMessaging() {
            return new WatcherThreadMessaging.HeadlessWatcherThreadMessaging();
        }

        @Override
        public Optional<ServerConnectionProps> getFallbackConnection(Runnable disconnectAction) {
            return Optional.empty();
        }

        @Override
        public void handleError(String error) {
            System.err.println("[trainer] engine error: " + error);
        }

        @Override
        public IServerStartupRemote getStartupRemote(IServerStartupRemote.ServerModelView serverModelView) {
            return null;
        }

        @Override
        public boolean promptGameStop(String status, String title, Path mapLocation) {
            return true;
        }

        @Override
        public PlayerTypes.Type getDefaultLocalPlayerType() {
            for (PlayerTypes.Type t : PlayerTypes.getBuiltInPlayerTypes()) {
                return t;
            }
            return null;
        }
    }
}
