package de.yahya.ai;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.zip.ZipFile;
import java.util.zip.ZipEntry;

public final class CelineRoomExactGlbReadV80Test {
    private static int cases;
    private static final String BASE = "models/room/source-fidelity/";
    private static final byte[] BYTES = {1, 2, 3, 4, 5, 6, 7};

    private static void check(boolean ok) {
        if (!ok) throw new AssertionError("GLB read case " + cases);
    }

    private static final class Stream extends InputStream {
        final byte[] bytes;
        final int chunk;
        int offset, closes;
        IOException readError, closeError;
        boolean zero, overcount;
        Stream(byte[] bytes, int chunk) { this.bytes = bytes; this.chunk = chunk; }
        @Override public int available() { throw new AssertionError("available must not be used"); }
        @Override public int read(byte[] out, int start, int count) throws IOException {
            if (readError != null) throw readError;
            if (zero) return 0;
            if (overcount) return count + 1;
            if (offset == bytes.length) return -1;
            int n = Math.min(Math.min(count, chunk), bytes.length - offset);
            System.arraycopy(bytes, offset, out, start, n);
            offset += n;
            return n;
        }
        @Override public int read() { return offset == bytes.length ? -1 : bytes[offset++] & 255; }
        @Override public void close() throws IOException { closes++; if (closeError != null) throw closeError; }
    }

    private static CelineRoomEnvironmentV80.RoomGlbSpec spec() throws Exception {
        StringBuilder digest = new StringBuilder();
        for (byte b : MessageDigest.getInstance("SHA-256").digest(BYTES)) {
            digest.append(String.format(java.util.Locale.ROOT, "%02x", b & 255));
        }
        return new CelineRoomEnvironmentV80.RoomGlbSpec("test", "test.glb", BYTES.length, digest.toString());
    }

    private static void failed(Stream stream, IOException expected, int errors) throws Exception {
        CelineRoomEnvironmentV80.CleanupReport report = new CelineRoomEnvironmentV80.CleanupReport(null);
        try {
            CelineRoomEnvironmentV80.readExactRoomGlb(stream, spec(), report);
            throw new AssertionError("bad stream accepted");
        } catch (IOException error) {
            check(expected == null || error == expected);
            check(report.primary == error && report.errors.size() == errors);
            check(!report.uncertain && stream.closes == 1);
            if (errors == 2) {
                check(report.errors.get(1) == stream.closeError);
                check(error.getSuppressed().length == (error == stream.closeError ? 0 : 1));
            }
        }
        cases++;
    }

    public static void main(String[] args) throws Exception {
        for (int chunk : new int[]{1, 3, 64}) {
            Stream stream = new Stream(BYTES, chunk);
            CelineRoomEnvironmentV80.CleanupReport report = new CelineRoomEnvironmentV80.CleanupReport(null);
            ByteBuffer buffer = CelineRoomEnvironmentV80.readExactRoomGlb(stream, spec(), report);
            check(buffer.isDirect() && buffer.order() == ByteOrder.nativeOrder());
            check(buffer.position() == 0 && buffer.limit() == BYTES.length && buffer.capacity() == BYTES.length);
            byte[] actual = new byte[BYTES.length];
            buffer.get(actual);
            check(Arrays.equals(BYTES, actual) && stream.closes == 1 && report.primary == null);
            cases++;
        }
        failed(new Stream(new byte[0], 3), null, 1);
        failed(new Stream(Arrays.copyOf(BYTES, 6), 3), null, 1);
        failed(new Stream(Arrays.copyOf(BYTES, 8), 3), null, 1);
        byte[] wrong = BYTES.clone(); wrong[3] ^= 1;
        failed(new Stream(wrong, 3), null, 1);
        Stream zero = new Stream(BYTES, 3); zero.zero = true; failed(zero, null, 1);
        Stream over = new Stream(BYTES, 3); over.overcount = true; failed(over, null, 1);
        IOException read = new IOException("read");
        IOException close = new IOException("close");
        Stream r = new Stream(BYTES, 3); r.readError = read; failed(r, read, 1);
        Stream c = new Stream(BYTES, 3); c.closeError = close; failed(c, close, 1);
        Stream both = new Stream(BYTES, 3); both.readError = read; both.closeError = close; failed(both, read, 2);
        IOException same = new IOException("same");
        Stream identical = new Stream(BYTES, 3); identical.readError = same; identical.closeError = same;
        failed(identical, same, 2);
        String[] ids = {"room_shell", "room_bed", "room_dresser", "room_plant_large", "room_plant_small",
                "room_floor_lamp", "room_nightstand_back", "room_nightstand_front", "room_lounge_chair",
                "room_rug", "room_foreground_table", "room_window_drapes", "room_wall_shelf_books", "room_round_mirror"};
        for (int i = 0; i < ids.length; i++) {
            String path = BASE + (i == 6 ? "room_nightstand_rear" : ids[i]) + ".glb";
            CelineRoomEnvironmentV80.RoomGlbSpec pinned = CelineRoomEnvironmentV80.requireRoomGlbSpec(i, path, ids[i]);
            check(pinned.length > 0 && pinned.sha256.matches("[0-9a-f]{64}"));
            cases++;
            for (int kind = 0; kind < 2; kind++) {
                try {
                    CelineRoomEnvironmentV80.requireRoomGlbSpec(i, kind == 0 ? path + ".wrong" : path,
                            kind == 1 ? ids[i] + "_wrong" : ids[i]);
                    throw new AssertionError("wrong identity accepted");
                } catch (IllegalStateException expected) { cases++; }
            }
            if (args.length == 1) {
                try (ZipFile apk = new ZipFile(args[0])) {
                    ZipEntry entry = apk.getEntry("assets/" + path);
                    check(entry != null && entry.getSize() == pinned.length);
                    CelineRoomEnvironmentV80.CleanupReport report = new CelineRoomEnvironmentV80.CleanupReport(null);
                    ByteBuffer buffer = CelineRoomEnvironmentV80.readExactRoomGlb(apk.getInputStream(entry), pinned, report);
                    check(buffer.position() == 0 && buffer.remaining() == pinned.length && report.primary == null);
                    cases++;
                }
            }
        }
        for (int i : new int[]{-1, 14}) {
            try {
                CelineRoomEnvironmentV80.requireRoomGlbSpec(i, "", "");
                throw new AssertionError("bad index accepted");
            } catch (IllegalStateException expected) { cases++; }
        }
        System.out.println("PASS " + cases + " exact GLB read cases");
    }
}
