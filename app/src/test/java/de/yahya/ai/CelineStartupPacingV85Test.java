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
        check(!p.takeSurfaceWake(3, true));
        p.waitingForSurface(3);
        check(!p.takeSurfaceWake(2, true));
        check(!p.takeSurfaceWake(4, true));
        check(!p.takeSurfaceWake(3, false));
        check(p.takeSurfaceWake(3, true));
        check(!p.takeSurfaceWake(3, true));
        p.nativeAttempt(3);
        p.waitingForSurface(3);
        check(!p.takeSurfaceWake(3, true));
        p.waitingForSurface(5);
        check(p.takeSurfaceWake(5, true));
        p.waitingForSurface(7);
        p.nativeAttempt(7);
        check(!p.takeSurfaceWake(7, true));
        p.waitingForSurface(9);
        check(!p.takeSurfaceWake(7, true));
        check(p.takeSurfaceWake(9, true));
        System.out.println("CelineStartupPacingV85Test PASS " + checks + "/" + checks);
    }
}
