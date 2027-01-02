package de.yahya.ai;

/** Host regression for the real floor/ceiling plane guard, not a native render proof. */
public final class CelineRoomShellPlanesV80Test {
    private static final float TOL = 0.002f;
    private static final float[] FLOOR = {-2.2f, -0.1f, -2.1f, 2.2f, 0f, 2.1f};
    private static final float[] CEILING = {-2.2f, 2.65f, -2.1f, 2.2f, 2.75f, 2.1f};

    private static boolean accepts(float[] floor, float[] ceiling) {
        try {
            CelineRoomEnvironmentV80.requireS25FloorCeilingPlanes(floor, ceiling, TOL);
            return true;
        } catch (IllegalStateException expected) {
            return false;
        }
    }

    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    // Previous footprint/centre/inner-height guard for compensated-drift controls.
    private static boolean oldSlabGuard(float[] b, boolean floor) {
        float width = b[3] - b[0], depth = b[5] - b[2];
        return Float.isFinite(width) && Float.isFinite(depth)
                && Math.abs(width - 4.40f) <= TOL && Math.abs(depth - 4.20f) <= TOL
                && Math.abs((b[0] + b[3]) * 0.5f) <= TOL
                && Math.abs((b[2] + b[5]) * 0.5f) <= TOL
                && Math.abs(floor ? b[4] : b[1] - 2.65f) <= TOL;
    }

    public static void main(String[] args) {
        int cases = 0;
        check(accepts(FLOOR, CEILING), "healthy original bounds"); cases++;
        for (int slab = 0; slab < 2; slab++) {
            for (int face = 0; face < 6; face++) {
                for (float sign : new float[] {-1f, 1f}) {
                    for (float drift : new float[] {0.0018f, 0.0027f}) {
                        float[] floor = FLOOR.clone(), ceiling = CEILING.clone();
                        (slab == 0 ? floor : ceiling)[face] += sign * drift;
                        check(accepts(floor, ceiling) == (drift < TOL), "individual face " + slab + "/" + face);
                        cases++;
                    }
                }
                for (float bad : new float[] {Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY}) {
                    float[] floor = FLOOR.clone(), ceiling = CEILING.clone();
                    (slab == 0 ? floor : ceiling)[face] = bad;
                    check(!accepts(floor, ceiling), "nonfinite face " + slab + "/" + face); cases++;
                }
            }
            for (int axis : new int[] {0, 2}) {
                for (float sign : new float[] {-1f, 1f}) {
                    float[] floor = FLOOR.clone(), ceiling = CEILING.clone();
                    float[] b = slab == 0 ? floor : ceiling;
                    b[axis] += sign * 0.0018f - 0.0009f;
                    b[axis + 3] += sign * 0.0018f + 0.0009f;
                    check(oldSlabGuard(b, slab == 0), "old guard accepted compensated drift");
                    check(!accepts(floor, ceiling), "compensated 2.7mm face drift"); cases++;
                }
            }
            float[] floor = FLOOR.clone(), ceiling = CEILING.clone();
            if (slab == 0) floor[1] = floor[4]; else ceiling[4] = ceiling[1];
            check(oldSlabGuard(slab == 0 ? floor : ceiling, slab == 0), "old guard accepted collapsed slab");
            check(!accepts(floor, ceiling), "collapsed slab"); cases++;
        }
        System.out.println("PASS " + cases + " cases");
    }
}
