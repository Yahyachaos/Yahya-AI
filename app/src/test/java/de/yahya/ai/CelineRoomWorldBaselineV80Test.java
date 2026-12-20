package de.yahya.ai;

/** Host regression: canonical world targets must not be rebased to observations. */
public final class CelineRoomWorldBaselineV80Test {
    private static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
    }

    private static float[] identity() {
        float[] m = new float[16];
        for (int i = 0; i < 16; i += 5) m[i] = 1f;
        return m;
    }

    private static void drift(int axis, float sign) {
        float[] wrapper = identity();
        float[] source = identity();
        float[] expected = CelineRoomEnvironmentV80.expectedRoomWorld(wrapper, source);
        float[] initial = expected.clone();
        initial[axis] += sign * 0.00009f;
        float[] later = initial.clone();
        later[axis] += sign * 0.00009f;
        check(CelineRoomEnvironmentV80.roomWorldMatrixDelta(initial, expected) <= 0.0001f,
                "initial permitted error");
        check(CelineRoomEnvironmentV80.roomWorldMatrixDelta(later, initial) <= 0.0001f,
                "old rebased target masks cumulative drift");
        check(CelineRoomEnvironmentV80.roomWorldMatrixDelta(later, expected) > 0.0001f,
                "original target rejects cumulative drift");
    }

    public static void main(String[] args) {
        float[] wrapper = identity();
        wrapper[0] = 2f;
        wrapper[12] = 3f;
        float[] original = identity();
        original[12] = 4f;
        float[] expected = CelineRoomEnvironmentV80.expectedRoomWorld(wrapper, original);
        check(expected[0] == 2f && expected[12] == 11f && expected[15] == 1f,
                "wrapper times original world, not reversed");
        check(CelineRoomEnvironmentV80.roomWorldMatrixDelta(expected.clone(), expected) == 0f,
                "healthy exact match");
        original[12] = 100f;
        wrapper[12] = -100f;
        check(expected[12] == 11f, "target independent of source arrays");
        for (int axis = 0; axis < 16; axis++) {
            drift(axis, 1f);
            drift(axis, -1f);
        }
        float[] invalid = expected.clone();
        invalid[0] = Float.NaN;
        try {
            CelineRoomEnvironmentV80.roomWorldMatrixDelta(invalid, expected);
            throw new AssertionError("nonfinite actual accepted");
        } catch (IllegalStateException good) { }
        try {
            CelineRoomEnvironmentV80.roomWorldMatrixDelta(expected, invalid);
            throw new AssertionError("nonfinite expected accepted");
        } catch (IllegalStateException good) { }
        System.out.println("37/37 host scenarios PASS (32 drift, 5 healthy/invalid); Matrix stub");
    }
}
