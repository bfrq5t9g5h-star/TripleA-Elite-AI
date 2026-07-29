/*
 * Decompiled with CFR 0.152.
 */
package games.strategy.triplea.ai.fast;

public final class ClaudeTargetWeights {
    private static final ThreadLocal<double[]> ACTIVE = new ThreadLocal();
    private static final double[] STOCK = new double[]{3.0, 8.0, 100.0, 2.0, 2.0, 32.0, 3.0, 2.0, 2.0, 3.0, 0.1, 2.0, 1.1, 2.0, 2.0, 100.0, 10.0};
    private static final int[] GROUP = new int[]{0, 1, 5, 3, 3, 2, 2, 3, 3, 4, 4, 3, 4, 3, 3, 5, 5};

    private ClaudeTargetWeights() {
    }

    public static void enter(double[] dArray) {
        if (dArray != null && dArray.length == 6) {
            ACTIVE.set(dArray);
        }
    }

    public static void exit() {
        ACTIVE.remove();
    }

    private static double v(int n) {
        double[] dArray = ACTIVE.get();
        if (dArray == null) {
            return STOCK[n];
        }
        return STOCK[n] * dArray[GROUP[n]];
    }

    public static double c0() {
        return ClaudeTargetWeights.v(0);
    }

    public static double c1() {
        return ClaudeTargetWeights.v(1);
    }

    public static double c2() {
        return ClaudeTargetWeights.v(2);
    }

    public static double c3() {
        return ClaudeTargetWeights.v(3);
    }

    public static double c4() {
        return ClaudeTargetWeights.v(4);
    }

    public static double c5() {
        return ClaudeTargetWeights.v(5);
    }

    public static double c6() {
        return ClaudeTargetWeights.v(6);
    }

    public static double c7() {
        return ClaudeTargetWeights.v(7);
    }

    public static double c8() {
        return ClaudeTargetWeights.v(8);
    }

    public static double c9() {
        return ClaudeTargetWeights.v(9);
    }

    public static double c10() {
        return ClaudeTargetWeights.v(10);
    }

    public static double c11() {
        return ClaudeTargetWeights.v(11);
    }

    public static double c12() {
        return ClaudeTargetWeights.v(12);
    }

    public static double c13() {
        return ClaudeTargetWeights.v(13);
    }

    public static double c14() {
        return ClaudeTargetWeights.v(14);
    }

    public static double c15() {
        return ClaudeTargetWeights.v(15);
    }

    public static double c16() {
        return ClaudeTargetWeights.v(16);
    }
}
