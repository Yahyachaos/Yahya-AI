package de.yahya.ai;

public final class CelineAvatarVisibilityGateTest {
    public static void main(String[] args) {
        int checks = 0;
        for (boolean visible : new boolean[]{false, true}) {
            for (String error : new String[]{null, "fatal"}) {
                for (boolean attached : new boolean[]{false, true}) {
                    boolean expected = visible && error == null && attached;
                    if (CelineAvatarVisibilityGate.accepts(visible, error, attached) != expected) {
                        throw new AssertionError("visibility admission mismatch");
                    }
                    checks++;
                }
            }
        }
        if (CelineAvatarVisibilityGate.accepts(false, null, true)) {
            throw new AssertionError("reproduced v85 false/null admission");
        }
        System.out.println("CelineAvatarVisibilityGateTest PASS " + (checks + 1) + "/9");
    }
}
