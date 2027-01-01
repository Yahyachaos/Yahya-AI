package de.yahya.ai;

public final class CelineStartupPacingV85Test {
    private static int checks;
    private static void check(boolean ok) {
        if (!ok) throw new AssertionError("check " + (checks + 1));
        checks++;
    }
    public static void main(String[] args) {
        CelineStartupPacingV85 p = new CelineStartupPacingV85();
        check(CelineStartupPacingV85.NORMAL_GAP_MS == 4000L);
        check(p.afterSkip(1, 3, true) == 1000L);
        check(p.afterSkip(1, 3, true) == 1000L);
        for (int i = 0; i < 10; i++) check(p.afterSkip(1, 3, true) == 4000L);
        check(p.afterSkip(1, 4, false) == 4000L);
        check(p.afterSkip(1, 4, true) == 1000L);
        check(p.afterSkip(1, 4, false) == 4000L);
        check(p.afterSkip(1, 4, true) == 1000L);
        check(p.afterSkip(1, 4, true) == 4000L);
        check(p.afterSkip(2, 4, true) == 1000L);
        check(p.afterSkip(2, 4, true) == 1000L);
        check(p.afterSkip(2, 4, true) == 4000L);
        System.out.println("CelineStartupPacingV85Test PASS " + checks + "/" + checks);
    }
}
