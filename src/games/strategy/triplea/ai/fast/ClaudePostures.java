/*
 * Decompiled with CFR 0.152.
 */
package games.strategy.triplea.ai.fast;

import java.util.HashMap;
import java.util.Map;

public final class ClaudePostures {
    private static final double[] ONES8 = new double[]{1.0, 1.0, 1.0, 1.0, 1.0, 1.0, 1.0, 1.0};
    private static final double[] ONES6 = new double[]{1.0, 1.0, 1.0, 1.0, 1.0, 1.0};
    private static final double[] ZERO3 = new double[]{0.0, 0.0, 0.0};
    public static final Posture BALANCED = new Posture("Balanced", ONES8, ONES6, ZERO3, ZERO3, ZERO3);
    private static final Map<String, Posture[]> BY_POWER = new HashMap<String, Posture[]>();

    private ClaudePostures() {
    }

    private static void def(String string, Posture ... postureArray) {
        Posture[] postureArray2 = new Posture[postureArray.length + 1];
        postureArray2[0] = BALANCED;
        System.arraycopy(postureArray, 0, postureArray2, 1, postureArray.length);
        BY_POWER.put(string, postureArray2);
    }

    public static Posture[] forPower(String string) {
        Posture[] postureArray;
        Posture[] postureArray2 = BY_POWER.get(string);
        if (postureArray2 != null) {
            postureArray = postureArray2;
        } else {
            Posture[] postureArray3 = new Posture[1];
            postureArray = postureArray3;
            postureArray3[0] = BALANCED;
        }
        return postureArray;
    }

    static {
        ClaudePostures.def("Germans", new Posture("Barbarossa", new double[]{1.15, 1.25, 0.95, 0.95, 0.6, 0.7, 1.0, 1.0}, new double[]{1.1, 1.15, 1.2, 0.85, 1.0, 0.7}, new double[]{0.0, -3.0, -2.0}, new double[]{0.0, -3.0, -2.0}, new double[]{0.0, 0.0, 0.0}), new Posture("AtlanticPressure", new double[]{0.9, 0.85, 1.0, 1.1, 1.3, 1.35, 1.0, 1.0}, new double[]{1.0, 1.1, 1.0, 1.1, 0.9, 1.3}, new double[]{2.0, 0.0, -2.0}, new double[]{2.0, 0.0, -2.0}, new double[]{0.06, 0.03, 0.0}), new Posture("FortressEurope", new double[]{1.05, 0.8, 1.25, 1.35, 0.9, 0.8, 1.15, 1.05}, new double[]{0.95, 0.9, 1.0, 1.1, 1.1, 0.85}, new double[]{4.0, 3.0, 0.0}, new double[]{4.0, 3.0, 0.0}, ZERO3));
        ClaudePostures.def("Japanese", new Posture("IndiaCrush", new double[]{1.1, 1.2, 0.95, 1.0, 0.9, 1.2, 1.0, 1.0}, new double[]{1.1, 1.2, 1.25, 0.85, 1.0, 0.9}, new double[]{0.0, -3.0, -3.0}, new double[]{0.0, -3.0, -3.0}, new double[]{0.0, 0.0, 0.0}), new Posture("PacificNavy", new double[]{0.9, 0.85, 0.95, 1.15, 1.35, 1.1, 1.0, 1.0}, new double[]{1.0, 1.0, 0.95, 1.05, 0.9, 1.35}, new double[]{2.0, 0.0, -2.0}, new double[]{2.0, 0.0, -2.0}, new double[]{0.05, 0.02, 0.0}), new Posture("ChinaFirst", new double[]{1.25, 1.15, 1.0, 0.95, 0.75, 0.85, 1.0, 1.0}, new double[]{1.15, 0.95, 1.0, 1.15, 1.1, 0.75}, new double[]{-3.0, 0.0, 0.0}, new double[]{-3.0, 0.0, 0.0}, new double[]{0.0, 0.0, 0.0}));
        ClaudePostures.def("Italians", new Posture("MedControl", new double[]{0.95, 0.95, 1.0, 1.05, 1.25, 1.2, 1.0, 1.0}, new double[]{1.0, 1.05, 1.0, 1.05, 0.95, 1.25}, ZERO3, ZERO3, ZERO3), new Posture("AfricaPush", new double[]{1.1, 1.2, 0.9, 1.0, 0.9, 1.15, 1.0, 1.0}, new double[]{1.1, 1.05, 1.1, 0.9, 1.05, 0.9}, new double[]{-2.0, -2.0, 0.0}, new double[]{-2.0, -2.0, 0.0}, ZERO3));
        ClaudePostures.def("Russians", new Posture("DeepDefense", new double[]{1.3, 0.8, 1.35, 0.95, 0.8, 0.8, 1.2, 1.1}, new double[]{0.95, 0.85, 1.0, 1.1, 1.15, 0.7}, new double[]{5.0, 4.0, 0.0}, new double[]{5.0, 4.0, 0.0}, new double[]{0.0, 0.04, 0.0}), new Posture("CounterOffensive", new double[]{1.15, 1.2, 1.05, 1.0, 0.75, 0.8, 1.05, 1.0}, new double[]{1.1, 1.1, 1.1, 0.95, 1.05, 0.7}, new double[]{3.0, 0.0, -4.0}, new double[]{3.0, 0.0, -4.0}, new double[]{0.05, 0.0, 0.0}));
        ClaudePostures.def("Americans", new Posture("AtlanticFirst", new double[]{1.0, 1.1, 0.95, 1.05, 1.15, 1.3, 1.0, 1.0}, new double[]{1.05, 1.1, 1.05, 1.0, 0.95, 1.2}, new double[]{0.0, -2.0, -3.0}, new double[]{0.0, -2.0, -3.0}, new double[]{0.06, 0.02, 0.0}), new Posture("PacificFirst", new double[]{0.9, 0.9, 0.95, 1.2, 1.35, 1.15, 1.0, 1.0}, new double[]{1.0, 1.05, 0.95, 1.05, 0.9, 1.3}, new double[]{0.0, -2.0, -3.0}, new double[]{0.0, -2.0, -3.0}, new double[]{0.06, 0.02, 0.0}));
        ClaudePostures.def("British", new Posture("ConvoyGuard", new double[]{1.0, 0.9, 1.15, 1.05, 1.25, 0.95, 1.1, 1.0}, new double[]{0.95, 0.95, 1.0, 1.05, 1.0, 1.15}, new double[]{3.0, 2.0, 0.0}, new double[]{3.0, 2.0, 0.0}, ZERO3), new Posture("MedPush", new double[]{1.05, 1.15, 0.95, 1.05, 1.0, 1.2, 1.0, 1.0}, new double[]{1.05, 1.05, 1.1, 0.9, 1.0, 1.0}, new double[]{-2.0, -2.0, 0.0}, new double[]{-2.0, -2.0, 0.0}, ZERO3), new Posture("AirCover", new double[]{0.95, 0.9, 1.05, 1.3, 1.0, 0.9, 1.0, 1.0}, ONES6, new double[]{2.0, 0.0, 0.0}, new double[]{2.0, 0.0, 0.0}, ZERO3));
        ClaudePostures.def("UK_Pacific", new Posture("IndiaFortress", new double[]{1.25, 0.85, 1.3, 1.05, 0.85, 0.8, 1.15, 1.05}, new double[]{0.95, 0.9, 1.0, 1.1, 1.1, 0.8}, new double[]{4.0, 3.0, 0.0}, new double[]{4.0, 3.0, 0.0}, ZERO3), new Posture("BurmaPush", new double[]{1.1, 1.2, 0.95, 1.05, 0.85, 1.0, 1.0, 1.0}, new double[]{1.1, 1.0, 1.05, 0.9, 1.05, 0.8}, new double[]{-2.0, -2.0, 0.0}, new double[]{-2.0, -2.0, 0.0}, ZERO3));
        ClaudePostures.def("ANZAC", new Posture("IslandShield", new double[]{1.0, 0.9, 1.2, 1.05, 1.2, 0.9, 1.1, 1.0}, new double[]{0.95, 0.95, 1.0, 1.05, 1.0, 1.1}, new double[]{3.0, 2.0, 0.0}, new double[]{3.0, 2.0, 0.0}, ZERO3), new Posture("Expedition", new double[]{1.0, 1.1, 0.95, 1.05, 1.0, 1.25, 1.0, 1.0}, new double[]{1.05, 1.0, 1.05, 0.95, 1.0, 1.05}, new double[]{-2.0, -2.0, 0.0}, new double[]{-2.0, -2.0, 0.0}, ZERO3));
        ClaudePostures.def("Chinese", new Posture("HoldTheLine", new double[]{1.35, 0.85, 1.25, 1.0, 1.0, 1.0, 1.0, 1.0}, new double[]{0.9, 0.9, 1.0, 1.15, 1.15, 1.0}, new double[]{5.0, 4.0, 2.0}, new double[]{5.0, 4.0, 2.0}, ZERO3), new Posture("Harass", new double[]{1.2, 1.15, 0.95, 1.0, 1.0, 1.0, 1.0, 1.0}, new double[]{1.1, 0.95, 1.0, 1.1, 1.05, 1.0}, new double[]{-3.0, -3.0, 0.0}, new double[]{-3.0, -3.0, 0.0}, ZERO3));
        ClaudePostures.def("French", new Posture[0]);
    }

    public static final class Posture {
        public final String name;
        public final double[] buyMult;
        public final double[] tgtMult;
        public final double[] winOff;
        public final double[] minOff;
        public final double[] resOff;

        Posture(String string, double[] dArray, double[] dArray2, double[] dArray3, double[] dArray4, double[] dArray5) {
            this.name = string;
            this.buyMult = dArray;
            this.tgtMult = dArray2;
            this.winOff = dArray3;
            this.minOff = dArray4;
            this.resOff = dArray5;
        }
    }
}
