package de.yahya.ai;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;

/** DEBUG-only command format; requests are claimed atomically by the actual camera owner. */
final class CelineCameraProofV85 {
    static final String FILE = "celine-ci-camera-frame-v85";
    static final class Request {
        final String nonce, requested;
        final boolean call;
        final Float zoom;
        Request(String nonce, boolean call, String requested, Float zoom) {
            this.nonce = nonce; this.call = call; this.requested = requested; this.zoom = zoom;
        }
        float apply(float current, float min, float max) {
            return zoom == null ? current : Math.max(min, Math.min(max, zoom));
        }
    }
    static Request parse(byte[] bytes) {
        if (bytes.length == 0 || bytes.length > 128) throw new IllegalArgumentException("camera request length");
        String[] parts = new String(bytes, StandardCharsets.US_ASCII).split(" ", -1);
        if (parts.length != 3 || !parts[0].matches("[0-9a-f]{32}") ||
                !(parts[1].equals("HOME") || parts[1].equals("CALL"))) {
            throw new IllegalArgumentException("camera request format");
        }
        Float zoom = null;
        if (!parts[2].equals("observe")) {
            if (!parts[2].matches("[0-9]+(\\.[0-9]+)?")) throw new IllegalArgumentException("camera request zoom");
            zoom = Float.parseFloat(parts[2]);
            if (!Float.isFinite(zoom)) throw new IllegalArgumentException("nonfinite camera zoom");
        }
        return new Request(parts[0], parts[1].equals("CALL"), parts[2], zoom);
    }
    static Request claim(File directory) throws IOException {
        File marker = new File(directory, FILE);
        if (!marker.exists()) return null;
        File claimed = File.createTempFile("camera-frame-", ".claim", directory);
        try {
            Files.move(marker.toPath(), claimed.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            byte[] data = new byte[129];
            int count = 0;
            try (InputStream in = Files.newInputStream(claimed.toPath())) {
                while (count < data.length) {
                    int n = in.read(data, count, data.length - count);
                    if (n < 0) break;
                    if (n == 0) throw new IOException("zero camera request read");
                    count += n;
                }
            }
            return parse(java.util.Arrays.copyOf(data, count));
        } finally {
            Files.deleteIfExists(claimed.toPath());
        }
    }
    private CelineCameraProofV85() {}
}
