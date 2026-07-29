package games.strategy.triplea.ai.fast;

import games.strategy.triplea.ai.fast.eval.EvalWeights;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.CopyOption;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileAttribute;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;
import java.util.Random;

/**
 * Learned-weight store and (1+1)-ES optimizer for the dlsAI search player (M5). Holds one
 * {@link PowerMind} per power — a {@code base} weight vector plus the current Gaussian {@code delta}
 * candidate — and evolves it across self-play games: a candidate ({@code base + delta}) is played
 * {@link #BATCH_SIZE} full games, and if its mean end-game fitness beats the running EMA incumbent it
 * is adopted (base += delta), otherwise reverted; either way a fresh delta is drawn. Fitness is the
 * end-of-game board state alone ({@code ClaudeScore}); there is no turn-level shaping.
 *
 * <p>The weight vector ({@link #KEYS}) is the ~10-parameter play-shaping set from the project plan:
 * search leaf-eval coefficients (material/production/victory-city/placement/front-pressure) plus
 * purchase (phase reserve, offense bias) and search (aggression) knobs. Crucially these tune only
 * <i>how</i> the AI plays — the fitness function {@code ClaudeScore} uses fixed board-control shares —
 * so the ES optimizes play toward a fixed objective rather than reshaping its own yardstick. The old
 * 23-knob {@code AbstractProAi} hyperparameter vector and the UCB posture bandit are gone.
 */
public final class ClaudeBrain {
    private static final Path DIR = ClaudeBrain.resolveDir();
    private static final String RUN_ID = ClaudeBrain.resolveRunId();
    private static final Object LOCK = new Object();

    private static Path resolveDir() {
        String s = System.getProperty("claude.ai.dir");
        if (s == null || s.isEmpty()) {
            s = System.getenv("CLAUDE_AI_DIR");
        }
        if (s != null && !s.isEmpty()) {
            return Paths.get(s);
        }
        return Paths.get(System.getProperty("user.home"), "triplea-claude-ai");
    }

    private static String resolveRunId() {
        String s = System.getProperty("claude.ai.runId");
        if (s == null || s.isEmpty()) {
            s = System.getenv("CLAUDE_AI_RUN_ID");
        }
        if (s != null && !s.isEmpty()) {
            return s.replaceAll("[^A-Za-z0-9_-]", "_");
        }
        return "pid" + ProcessHandle.current().pid() + "-" + Integer.toHexString(new Random().nextInt(0xFFFF));
    }

    // Learned play-shaping weights (M5). Index order is the EvalWeights constructor order.
    static final String[] KEYS = new String[] {
        "eval.materialWeight",
        "eval.productionWeight",
        "eval.victoryCityWeight",
        "eval.placementCapacity",
        "eval.frontPressure",
        "purchase.reserve.early",
        "purchase.reserve.mid",
        "purchase.reserve.late",
        "purchase.offenseBias",
        "search.aggressionBias",
    };
    static final int N = KEYS.length;
    // Defaults reproduce the pre-M5 fixed search eval (material 1, production 1, victory-city 3) and
    // add the two new eval terms at conservative magnitudes; purchase reserve starts inert (spend all)
    // and offense bias neutral, aggression neutral. Kept identical to EvalWeights.defaults().
    private static final double[] DEFAULTS = new double[] {1.0, 1.0, 3.0, 2.0, 0.3, 0.0, 0.0, 0.0, 1.0, 0.0};
    private static final double[] LO = new double[] {0.4, 0.4, 1.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.4, -3.0};
    private static final double[] HI = new double[] {2.5, 2.5, 6.0, 8.0, 3.0, 0.4, 0.4, 0.4, 2.5, 3.0};
    private static final double[] SIGMA0 = new double[] {0.10, 0.10, 0.25, 0.40, 0.15, 0.03, 0.03, 0.03, 0.10, 0.30};

    // Optimizer: (1+1)-style ES. Each candidate = base + Gaussian delta, evaluated over BATCH_SIZE
    // full games; a candidate whose mean fitness beats the running EMA baseline is ADOPTED (step 1.0),
    // otherwise DISCARDED. A large batch makes the keep/revert decision robust to per-game variance.
    private static final int BATCH_SIZE = 6;
    private static final double STEP_KEEP = 1.0;
    private static final double SIGMA_DECAY_GAMES = 80.0;

    private final Map<String, PowerMind> minds = new HashMap<>();

    /**
     * The learned weights for {@code power} this turn ({@code base + delta}, each clamped to its legal
     * range). Immutable; safe to hold for the duration of a decision. Threaded into the search and
     * purchase planner.
     */
    public EvalWeights evalWeights(String power) {
        PowerMind pm = mind(power);
        synchronized (LOCK) {
            return new EvalWeights(
                    active(pm, 0), active(pm, 1), active(pm, 2), active(pm, 3), active(pm, 4),
                    active(pm, 5), active(pm, 6), active(pm, 7), active(pm, 8), active(pm, 9));
        }
    }

    private double active(PowerMind pm, int i) {
        return clamp(pm.base[i] + pm.delta[i], LO[i], HI[i]);
    }

    /**
     * End of game: score fitness from the final board state alone and run one step of the ES. A
     * candidate (base + delta) is played BATCH_SIZE times; if its mean end-game score beats the
     * incumbent EMA it is adopted, otherwise discarded, then a fresh delta is drawn. {@code firstScore}
     * is kept only for the history log; {@code finalScore} is the fitness.
     */
    public void finishGame(String power, int round, double firstScore, double finalScore) {
        synchronized (LOCK) {
            PowerMind pm = mind(power);
            if (pm.finished) {
                return;
            }
            pm.finished = true;

            double gameFitness = Double.isNaN(finalScore) ? 0.0 : finalScore;
            boolean win = gameFitness > 0.5;

            ++pm.games;
            ++pm.batchCount;
            pm.batchFitnessSum += gameFitness;

            boolean batchDone = false;
            boolean adopted = false;
            if (pm.batchCount >= BATCH_SIZE) {
                double candidateMean = pm.batchFitnessSum / (double) pm.batchCount;
                if (!pm.emaInitialized) {
                    adopted = true; // first candidate seeds the incumbent
                    pm.ema = candidateMean;
                    pm.emaInitialized = true;
                } else if (candidateMean >= pm.ema) {
                    adopted = true; // candidate beat the incumbent -> take it
                    pm.ema = 0.6 * candidateMean + 0.4 * pm.ema;
                } else {
                    pm.ema = 0.9 * pm.ema + 0.1 * candidateMean; // keep incumbent, nudge estimate
                }
                if (adopted) {
                    for (int i = 0; i < N; ++i) {
                        pm.base[i] = clamp(pm.base[i] + STEP_KEEP * pm.delta[i], LO[i], HI[i]);
                    }
                }
                pm.batchCount = 0;
                pm.batchFitnessSum = 0.0;
                drawDelta(pm);
                batchDone = true;
            }

            try {
                saveWeights(power, pm);
                appendHistory(power, pm, round, firstScore, finalScore, gameFitness, batchDone, adopted);
            } catch (IOException e) {
                logError("persist", e);
            }
            log(String.format(
                    "game end: %s games=%d round=%d finalScore=%.4f win=%s ema=%.4f %s",
                    power, pm.games, round, finalScore, win, pm.ema,
                    batchDone ? (adopted ? "candidate ADOPTED" : "candidate discarded") : "mid-batch"));
        }
    }

    private PowerMind mind(String power) {
        synchronized (LOCK) {
            PowerMind pm = minds.get(power);
            if (pm == null) {
                pm = load(power);
                minds.put(power, pm);
                log(String.format(
                        "game start: %s games=%d material=%.2f%+.2f frontPressure=%.2f%+.2f aggression=%.2f%+.2f",
                        power, pm.games,
                        pm.base[0], pm.delta[0], pm.base[4], pm.delta[4], pm.base[9], pm.delta[9]));
            }
            return pm;
        }
    }

    private double sigma(int i, int games) {
        return SIGMA0[i] / (1.0 + (double) games / SIGMA_DECAY_GAMES);
    }

    private void drawDelta(PowerMind pm) {
        Random random = new Random();
        for (int i = 0; i < N; ++i) {
            pm.delta[i] = random.nextGaussian() * sigma(i, pm.games);
        }
    }

    private PowerMind load(String power) {
        PowerMind pm = new PowerMind();
        System.arraycopy(DEFAULTS, 0, pm.base, 0, N);
        boolean hasDelta = false;
        try {
            Path path = weightsFile(power);
            if (Files.isRegularFile(path, new LinkOption[0])) {
                Properties props = new Properties();
                props.load(Files.newBufferedReader(path, StandardCharsets.UTF_8));
                for (int i = 0; i < N; ++i) {
                    pm.base[i] = parse(props, "base." + KEYS[i], pm.base[i], LO[i], HI[i]);
                    if (props.getProperty("delta." + KEYS[i]) == null) {
                        continue;
                    }
                    pm.delta[i] = parseRaw(props, "delta." + KEYS[i], 0.0);
                    hasDelta = true;
                }
                pm.ema = parseRaw(props, "fitness.ema", 0.0);
                pm.emaInitialized = Boolean.parseBoolean(props.getProperty("fitness.emaInit", "false"));
                pm.games = (int) parseRaw(props, "games", 0.0);
                pm.batchCount = (int) parseRaw(props, "batch.count", 0.0);
                pm.batchFitnessSum = parseRaw(props, "batch.fitnessSum", 0.0);
            }
        } catch (IOException | RuntimeException e) {
            logError("load " + power, e);
        }
        // Fresh mind, or a persisted file predating this key set (no deltas parsed): start a new
        // candidate. Also redraw when mid-batch state was lost, so we never evaluate a zero delta.
        if (!hasDelta || pm.batchCount == 0) {
            drawDelta(pm);
        }
        return pm;
    }

    private void saveWeights(String power, PowerMind pm) throws IOException {
        Files.createDirectories(DIR, new FileAttribute[0]);
        Properties props = new Properties();
        for (int i = 0; i < N; ++i) {
            props.setProperty("base." + KEYS[i], String.format("%.5f", pm.base[i]));
            props.setProperty("delta." + KEYS[i], String.format("%.5f", pm.delta[i]));
        }
        props.setProperty("fitness.ema", String.format("%.5f", pm.ema));
        props.setProperty("fitness.emaInit", String.valueOf(pm.emaInitialized));
        props.setProperty("games", String.valueOf(pm.games));
        props.setProperty("batch.count", String.valueOf(pm.batchCount));
        props.setProperty("batch.fitnessSum", String.format("%.5f", pm.batchFitnessSum));
        props.setProperty("schema", "m5");
        try (BufferedWriter w = Files.newBufferedWriter(weightsFile(power), StandardCharsets.UTF_8, new OpenOption[0])) {
            props.store(w, "Claude AI learned weights for " + power + " (run " + RUN_ID + ")");
        }
    }

    private static final String HISTORY_HEADER_PREFIX = "timestamp,power,gamesPlayed,";

    private void appendHistory(
            String power, PowerMind pm, int round, double firstScore, double finalScore,
            double fitness, boolean batchDone, boolean adopted) throws IOException {
        Files.createDirectories(DIR, new FileAttribute[0]);
        Path path = DIR.resolve("history.csv");
        StringBuilder header = new StringBuilder(
                "timestamp,power,gamesPlayed,lastRound,firstScore,finalScore,fitness,ema,batchDone,kept");
        for (String key : KEYS) {
            header.append(',').append(key);
        }
        header.append('\n');
        // Rotate an existing history whose columns predate this key set, so we never append rows with
        // a mismatched width to an old file.
        if (Files.exists(path, new LinkOption[0])) {
            String firstLine;
            try (BufferedReader r = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
                firstLine = r.readLine();
            }
            if (firstLine == null || !firstLine.startsWith(HISTORY_HEADER_PREFIX)) {
                Files.move(path, DIR.resolve("history-old-" + System.currentTimeMillis() + ".csv"), new CopyOption[0]);
            }
        }
        if (!Files.exists(path, new LinkOption[0])) {
            Files.write(path, header.toString().getBytes(StandardCharsets.UTF_8), new OpenOption[0]);
        }
        StringBuilder row = new StringBuilder(String.format(
                "%s,%s,%d,%d,%.4f,%.4f,%.4f,%.4f,%s,%s",
                LocalDateTime.now(), power, pm.games, round, firstScore, finalScore, fitness, pm.ema, batchDone, adopted));
        for (int i = 0; i < N; ++i) {
            row.append(String.format(",%.4f", pm.base[i]));
        }
        row.append(System.lineSeparator());
        Files.write(path, row.toString().getBytes(StandardCharsets.UTF_8), StandardOpenOption.APPEND);
    }

    private static Path weightsFile(String power) {
        return DIR.resolve("weights-" + power.replaceAll("[^A-Za-z0-9_-]", "_") + ".properties");
    }

    private static double parseRaw(Properties props, String key, double def) {
        try {
            return Double.parseDouble(props.getProperty(key, String.valueOf(def)));
        } catch (NumberFormatException e) {
            return def;
        }
    }

    private static double parse(Properties props, String key, double def, double lo, double hi) {
        return clamp(parseRaw(props, key, def), lo, hi);
    }

    private static double clamp(double v, double lo, double hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    public static void log(String msg) {
        synchronized (LOCK) {
            try {
                Files.createDirectories(DIR, new FileAttribute[0]);
                Files.write(
                        DIR.resolve("claude-ai.log"),
                        (LocalDateTime.now() + "  " + msg + System.lineSeparator()).getBytes(StandardCharsets.UTF_8),
                        StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            } catch (IOException e) {
                // best-effort logging
            }
        }
    }

    public static void logError(String where, Throwable t) {
        StringWriter sw = new StringWriter();
        t.printStackTrace(new PrintWriter(sw));
        log("ERROR in " + where + ": " + t + "\n" + sw);
    }

    private static final class PowerMind {
        final double[] base = new double[N];
        final double[] delta = new double[N];
        double ema;
        boolean emaInitialized;
        int games;
        int batchCount;
        double batchFitnessSum;
        boolean finished;
    }
}
