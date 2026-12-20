package de.yahya.ai;

import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;

public final class CelineRoomExactLayoutReadV80Test {
    private static int cases;
    private static final byte[] ORIGINAL = new byte[6077];
    static { for (int i = 0; i < ORIGINAL.length; i++) ORIGINAL[i] = (byte) i; }

    private static final class Stream extends InputStream {
        final byte[] source;
        int offset, closes, reads;
        int chunk = 4096;
        boolean zero;
        IOException readError, closeError;
        Stream(byte[] source) { this.source = source; }
        @Override public int available() { throw new AssertionError("available must not be used"); }
        @Override public int read(byte[] b, int off, int len) throws IOException {
            reads++;
            if (readError != null) throw readError;
            if (zero) return 0;
            if (offset == source.length) return -1;
            int n = Math.min(Math.min(len, chunk), source.length - offset);
            System.arraycopy(source, offset, b, off, n);
            offset += n;
            return n;
        }
        @Override public int read() { return offset == source.length ? -1 : source[offset++] & 255; }
        @Override public void close() throws IOException {
            closes++;
            if (closeError != null) throw closeError;
        }
    }

    private static void check(boolean value) {
        if (!value) throw new AssertionError("case " + cases);
    }

    private static void accepted(int chunk) throws Exception {
        Stream in = new Stream(ORIGINAL);
        in.chunk = chunk;
        CelineRoomEnvironmentV80.CleanupReport report = new CelineRoomEnvironmentV80.CleanupReport(null);
        check(Arrays.equals(ORIGINAL, CelineRoomEnvironmentV80.readExactLayoutBytes(in, report)));
        check(in.closes == 1 && report.primary == null && report.errors.isEmpty());
        cases++;
    }

    private static void rejected(Stream in, Throwable expected, int errorCount) throws Exception {
        CelineRoomEnvironmentV80.CleanupReport report = new CelineRoomEnvironmentV80.CleanupReport(null);
        try {
            CelineRoomEnvironmentV80.readExactLayoutBytes(in, report);
            throw new AssertionError("accepted invalid input");
        } catch (IOException error) {
            check(expected == null || error == expected);
            check(report.primary == error && report.errors.size() == errorCount);
            check(!report.uncertain && in.closes == 1);
            if (errorCount == 2) {
                check(report.steps.get(0).equals("S25 layout read"));
                check(report.steps.get(1).equals("S25 layout close"));
                check(report.errors.get(1) == in.closeError);
                check(error.getSuppressed().length == (error == in.closeError ? 0 : 1));
            }
            cases++;
        }
    }

    public static void main(String[] args) throws Exception {
        accepted(1); accepted(4096); accepted(6077);
        rejected(new Stream(new byte[0]), null, 1);
        rejected(new Stream(Arrays.copyOf(ORIGINAL, 6076)), null, 1);
        Stream extra = new Stream(Arrays.copyOf(ORIGINAL, 6078));
        rejected(extra, null, 1); check(extra.offset == 6078);
        Stream zero = new Stream(ORIGINAL); zero.zero = true;
        rejected(zero, null, 1); check(zero.reads == 1);
        Stream read = new Stream(ORIGINAL); read.readError = new IOException("read");
        rejected(read, read.readError, 1);
        Stream close = new Stream(ORIGINAL); close.closeError = new IOException("close");
        rejected(close, close.closeError, 1);
        Stream both = new Stream(ORIGINAL); both.readError = new IOException("read");
        both.closeError = new IOException("close"); rejected(both, both.readError, 2);
        Stream same = new Stream(ORIGINAL); same.readError = new IOException("same");
        same.closeError = same.readError; rejected(same, same.readError, 2);
        System.out.println("Exact layout read: " + cases + "/11 PASS");
    }
}
