package de.yahya.ai;

import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * v85 measured, stationary S25 presentation candidate. These values apply only
 * to the exact APK GLB measured in PR #121 comment 8235813844 and after V61
 * normalization. Never infer identity from a filename, size or bone names.
 * Bind-pose measurements are not animated or native visual acceptance.
 */
final class CelineMeasuredPresentationV85 {
    static final String MEASURED_SHA256 =
            "f54ce849fae239e2a4c6343508f5facb18c6a14c5e6ae6a88e05a913a0e57bc2";
    static final float ROOT_X = -1.40f;
    static final float ROOT_Z = -0.24f;
    static final float SOLE_LIFT_M = 0.05214612f;
    static final float YAW_DEG = 150.0f;
    static final double EYE_X = -0.20;
    static final double EYE_Y = 1.65;
    static final double EYE_Z = -1.30;
    static final double HOME_TARGET_Y = 0.935;
    static final double CALL_TARGET_Y = 1.36;
    static final double MEASURED_ASPECT = 0.45;

    private CelineMeasuredPresentationV85() {}

    static String sha256(ByteBuffer bytes) {
        try {
            MessageDigest hasher = MessageDigest.getInstance("SHA-256");
            hasher.update(bytes.asReadOnlyBuffer());
            byte[] digest = hasher.digest();
            char[] hex = "0123456789abcdef".toCharArray();
            char[] out = new char[digest.length * 2];
            for (int i = 0; i < digest.length; i++) {
                int value = digest[i] & 0xff;
                out[2 * i] = hex[value >>> 4];
                out[2 * i + 1] = hex[value & 15];
            }
            return new String(out);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable", impossible);
        }
    }

    static boolean matches(byte[] bytes) {
        return MEASURED_SHA256.equals(sha256(ByteBuffer.wrap(bytes)));
    }

    static double focalLength(boolean call, double aspect) {
        return focalLength(call, aspect, call ? 0.70 : 1.0);
    }

    // Camera-only candidate following the real #1930 normal/head/face
    // shortfall. In addition to dolly, progressively narrow the lens and
    // track the standing head. The existing user zoom range is unchanged.
    static double focalLength(boolean call, double aspect, double rawZoom) {
        if (!Double.isFinite(aspect) || aspect <= 0.0 || !Double.isFinite(rawZoom)) {
            throw new IllegalArgumentException("Invalid presentation aspect or zoom");
        }
        double lens = call ? callRamp(rawZoom, 15.0, 18.0, 26.0, 36.0) : 13.0;
        return lens * Math.min(1.0, aspect / MEASURED_ASPECT);
    }

    static double targetHeight(boolean call, double rawZoom) {
        if (!Double.isFinite(rawZoom)) throw new IllegalArgumentException("Invalid presentation zoom");
        return call ? callRamp(rawZoom, CALL_TARGET_Y, 1.38, 1.53, 1.63) : HOME_TARGET_Y;
    }

    private static double callRamp(double zoom, double base, double normal, double head, double face) {
        if (zoom <= 0.70) return base;
        if (zoom <= 1.20) return base + (normal - base) * ((zoom - 0.70) / 0.50);
        if (zoom <= 1.35) return normal + (head - normal) * ((zoom - 1.20) / 0.15);
        if (zoom <= 1.50) return head + (face - head) * ((zoom - 1.35) / 0.15);
        return face;
    }
}
