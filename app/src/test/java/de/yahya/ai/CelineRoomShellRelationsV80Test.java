package de.yahya.ai;

public final class CelineRoomShellRelationsV80Test {
    private static final double TOLERANCE = 0.002f;
    private static int cases;

    private static float[][] original() {
        return new float[][] {
                {-2.30f, -0.10f, -2.10f, 2.30f, 2.75f, 2.20f},
                {-2.20f, -0.10f, -2.10f, 2.20f, 0f, 2.10f},
                {-2.20f, 2.65f, -2.10f, 2.20f, 2.75f, 2.10f},
                {-2.20f, 0f, 2.10f, 2.20f, 2.65f, 2.20f},
                {-2.30f, 0f, -2.10f, -2.20f, 2.65f, 2.10f},
                {2.20f, 0f, -2.10f, 2.30f, 2.65f, 2.10f}
        };
    }

    private static void updateShell(float[][] b) {
        for (int a = 0; a < 3; a++) {
            b[0][a] = Float.POSITIVE_INFINITY;
            b[0][a+3] = Float.NEGATIVE_INFINITY;
            for (int p = 1; p < b.length; p++) {
                b[0][a] = Math.min(b[0][a], b[p][a]);
                b[0][a+3] = Math.max(b[0][a+3], b[p][a+3]);
            }
        }
    }

    private static String verify(float[][] b) {
        updateShell(b);
        return CelineRoomEnvironmentV80.requireS25ShellRelations(
                b[0], b[1], b[2], b[3], b[4], b[5], TOLERANCE);
    }

    private static void accepted(float[][] b) {
        String result = verify(b);
        if (result.trim().split(" +").length != 36 || !result.contains("ceilingClearDepth_m=")) {
            throw new AssertionError("incomplete shell relation evidence: " + result);
        }
        cases++;
    }

    private static void rejected(float[][] b, String name) {
        try {
            verify(b);
        } catch (IllegalStateException expected) {
            if (!expected.getMessage().contains(" " + name + " actual=")) {
                throw new AssertionError("unexpected failed relation: " + expected.getMessage());
            }
            cases++;
            return;
        }
        throw new AssertionError("accepted invalid " + name);
    }

    // Both individual coordinates are within 2 mm. Their difference is not.
    private static void opposing(int p, int i, int q, int j, String name) {
        for (int sign : new int[] {-1, 1}) {
            float[][] b = original();
            b[p][i] += sign * 0.0018f;
            b[q][j] -= sign * 0.0018f;
            rejected(b, name);
        }
    }

    public static void main(String[] args) {
        accepted(original());
        for (int p = 1; p <= 5; p++) {
            for (int i = 0; i < 6; i++) {
                for (int sign : new int[] {-1, 1}) {
                    float[][] b = original();
                    b[p][i] += sign * 0.0009f;
                    accepted(b);
                }
            }
        }
        opposing(5, 0, 4, 3, "clearX");
        opposing(2, 1, 1, 4, "clearY");
        // Changing all front edges makes the clear depth fail in both directions.
        for (int sign : new int[] {-1, 1}) {
            float[][] b = original();
            b[3][2] += sign * 0.0018f;
            for (int p : new int[] {1, 2, 4, 5}) b[p][2] -= sign * 0.0018f;
            rejected(b, "clearZ");
        }
        opposing(3, 3, 3, 0, "backSpanX");
        opposing(3, 4, 3, 1, "backSpanY");
        // Each isolated wall span can drift despite valid individual faces.
        opposing(3, 5, 3, 2, "backSpanZ");
        opposing(4, 3, 4, 0, "leftSpanX");
        opposing(4, 4, 4, 1, "leftSpanY");
        opposing(4, 5, 4, 2, "leftSpanZ");
        opposing(5, 3, 5, 0, "rightSpanX");
        opposing(5, 4, 5, 1, "rightSpanY");
        opposing(5, 5, 5, 2, "rightSpanZ");
        opposing(1, 4, 1, 1, "floorThickness");
        opposing(2, 4, 2, 1, "ceilingThickness");
        opposing(3, 1, 1, 4, "backFloorJoint");
        opposing(2, 1, 3, 4, "backCeilingJoint");
        opposing(1, 0, 4, 3, "floorLeftJoint");
        opposing(5, 0, 1, 3, "floorRightJoint");
        opposing(3, 2, 1, 5, "floorBackJoint");
        opposing(2, 0, 4, 3, "ceilingLeftJoint");
        opposing(5, 0, 2, 3, "ceilingRightJoint");
        opposing(3, 2, 2, 5, "ceilingBackJoint");
        opposing(3, 0, 4, 3, "backLeftJoint");
        opposing(5, 0, 3, 3, "backRightJoint");
        opposing(4, 1, 1, 4, "leftFloorJoint");
        opposing(5, 1, 1, 4, "rightFloorJoint");
        opposing(2, 1, 4, 4, "leftCeilingJoint");
        opposing(2, 1, 5, 4, "rightCeilingJoint");
        for (int p : new int[] {1, 2, 4, 5}) {
            String name = new String[] {"", "floor", "ceiling", "", "left", "right"}[p];
            float[][] b = original();
            b[p][2] += 0.0018f;
            b[p == 1 ? 2 : 1][2] -= 0.0018f;
            rejected(b, name + "FrontJoint");
            b = original();
            b[p][2] += 0.0018f;
            b[3][2] -= 0.0018f;
            rejected(b, name + "ClearDepth");
        }
        System.out.println(cases + "/" + cases + " PASS");
    }
}
