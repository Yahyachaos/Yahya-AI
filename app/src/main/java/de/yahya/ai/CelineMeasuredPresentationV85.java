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
    static final double EYE_Y = 1.95;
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
        if (!Double.isFinite(aspect) || aspect <= 0.0) {
            throw new IllegalArgumentException("Invalid presentation aspect");
        }
        // Keep horizontal framing of the measured .45 aspect on narrower
        // viewports; larger ones retain the measured vertical focal length.
        return (call ? 15.0 : 14.0) * Math.min(1.0, aspect / MEASURED_ASPECT);
    }
}
