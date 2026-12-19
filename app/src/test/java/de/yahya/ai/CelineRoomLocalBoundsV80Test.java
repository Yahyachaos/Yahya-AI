package de.yahya.ai;

public final class CelineRoomLocalBoundsV80Test {
    private static int cases;

    private static void rejected(Runnable action) {
        try {
            action.run();
            throw new AssertionError("Invalid local Box accepted");
        } catch (IllegalStateException expected) { cases++; }
    }

    public static void main(String[] args) {
        final int entity = 42;
        int[] calls = {0};
        Object box = new Object();
        if (CelineRoomEnvironmentV80.readCheckedRoomBox(entity, 7, instance -> {
            if (instance != 7) throw new AssertionError("Wrong instance");
            calls[0]++;
            return box;
        }) != box || calls[0] != 1) throw new AssertionError("Healthy getter");
        cases++;
        rejected(() -> CelineRoomEnvironmentV80.readCheckedRoomBox(entity, 0, instance -> {
            throw new AssertionError("Getter called with reserved zero handle");
        }));
        rejected(() -> CelineRoomEnvironmentV80.readCheckedRoomBox(entity, 7, instance -> null));
        IllegalStateException failure = new IllegalStateException("getter failure");
        try {
            CelineRoomEnvironmentV80.readCheckedRoomBox(entity, 7, instance -> { throw failure; });
            throw new AssertionError("Getter failure swallowed");
        } catch (IllegalStateException actual) {
            if (actual != failure) throw new AssertionError("Primary failure changed");
            cases++;
        }
        float[] center = {-2f, 0f, 2f};
        float[] extent = {1f, 2f, 3f};
        for (float[] healthy : new float[][]{extent, {0f, 2f, 3f}, {-0f, 0f, 0f}}) {
            CelineRoomEnvironmentV80.requireRoomLocalBounds(entity, center, healthy);
            cases++;
        }
        for (int axis = 0; axis < 3; axis++) {
            for (float invalid : new float[]{Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY}) {
                float[] c = center.clone(); c[axis] = invalid;
                rejected(() -> CelineRoomEnvironmentV80.requireRoomLocalBounds(entity, c, extent));
                float[] e = extent.clone(); e[axis] = invalid;
                rejected(() -> CelineRoomEnvironmentV80.requireRoomLocalBounds(entity, center, e));
            }
            float[] e = extent.clone(); e[axis] = -e[axis];
            rejected(() -> CelineRoomEnvironmentV80.requireRoomLocalBounds(entity, center, e));
        }
        for (float[] malformed : new float[][]{null, new float[2], new float[4]}) {
            rejected(() -> CelineRoomEnvironmentV80.requireRoomLocalBounds(entity, malformed, extent));
            rejected(() -> CelineRoomEnvironmentV80.requireRoomLocalBounds(entity, center, malformed));
        }
        System.out.println("PASS " + cases + " Room local Box cases");
    }
}
