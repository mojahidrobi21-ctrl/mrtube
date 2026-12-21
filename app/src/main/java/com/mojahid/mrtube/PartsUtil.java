package com.mojahid.mrtube;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.util.List;

/**
 * Pure-Java helpers for split-parts update downloads (no Android APIs, so
 * they are unit-testable on a plain JVM).
 *
 * The APK is too large for a single GitHub file (>100 MB), so releases are
 * published as base64 text split into parts (releases/vX.Y/part-001.b64 …).
 * The updater downloads the parts in order and stream-decodes them into
 * one APK file, then verifies SHA-256.
 */
public final class PartsUtil {
    private PartsUtil() {}

    public interface ByteCounter { void onBytes(long total); }

    /** True when the parts list looks usable (non-empty, all https URLs). */
    public static boolean isValidParts(List<String> parts) {
        if (parts == null || parts.isEmpty()) return false;
        for (String p : parts) {
            if (p == null || !p.startsWith("https://")) return false;
        }
        return true;
    }

    /** Approx decoded byte size of base64 text of the given length. */
    public static long estimateDecodedSize(long base64Length) {
        if (base64Length <= 0) return -1;
        return base64Length * 3 / 4;
    }

    public static String sha256Hex(byte[] data) {
        try {
            return toHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (Exception e) {
            return "";
        }
    }

    public static boolean sha256Matches(String expectedHex, String actualHex) {
        if (expectedHex == null || expectedHex.trim().isEmpty()) return true; // not provided
        if (actualHex == null) return false;
        return expectedHex.trim().equalsIgnoreCase(actualHex.trim());
    }

    public static String toHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) sb.append(String.format("%02x", b & 0xFF));
        return sb.toString();
    }

    private static int b64Value(char c) {
        if (c >= 'A' && c <= 'Z') return c - 'A';
        if (c >= 'a' && c <= 'z') return c - 'a' + 26;
        if (c >= '0' && c <= '9') return c - '0' + 52;
        if (c == '+') return 62;
        if (c == '/') return 63;
        return -1;
    }

    /**
     * Streaming base64 decoder: constant memory, tolerant of whitespace /
     * newlines, and safe when a part boundary falls in the middle of a
     * 4-char block — feed parts one after another into the SAME decoder
     * instance and call {@link Decoder#finish()} at the very end.
     */
    public static final class Decoder {
        private final int[] quad = new int[4];
        private int quadLen = 0;
        private boolean sawPadding = false;
        private long written = 0;

        public long written() { return written; }

        /** Decode one chunk of base64 text; returns bytes written. */
        public long feed(byte[] buf, int off, int len, OutputStream out) throws IOException {
            long before = written;
            byte[] tmp = new byte[3];
            for (int i = off; i < off + len; i++) {
                char c = (char) (buf[i] & 0xFF);
                if (c == '=') {
                    sawPadding = true;
                    quad[quadLen++] = -2; // padding marker
                } else {
                    int v = b64Value(c);
                    if (v < 0) continue; // whitespace / newline / junk
                    if (sawPadding) throw new IOException("base64 padding-এর পরে data");
                    quad[quadLen++] = v;
                }
                if (quadLen == 4) {
                    written += emitQuad(out, tmp);
                    quadLen = 0;
                }
            }
            return written - before;
        }

        /** Flush the final partial block. Call once after the last part. */
        public long finish(OutputStream out) throws IOException {
            if (quadLen == 0) return 0;
            if (quadLen == 1) throw new IOException("ভাঙা base64 data");
            // Pad missing chars as '='.
            while (quadLen < 4) quad[quadLen++] = -2;
            long n = emitQuad(out, new byte[3]);
            quadLen = 0;
            written += n;
            return n;
        }

        private int emitQuad(OutputStream out, byte[] tmp) throws IOException {
            int a = quad[0], b = quad[1], c = quad[2], d = quad[3];
            if (a < 0 || b < 0) throw new IOException("ভাঙা base64 data");
            int count = 0;
            tmp[count++] = (byte) ((a << 2) | (b >> 4));
            if (c >= 0) {
                tmp[count++] = (byte) (((b & 0xF) << 4) | (c >> 2));
                if (d >= 0) tmp[count++] = (byte) (((c & 0x3) << 6) | d);
            }
            out.write(tmp, 0, count);
            return count;
        }
    }

    /** Convenience: decode a whole stream. */
    public static long decodeStream(InputStream in, OutputStream out, ByteCounter counter)
            throws IOException {
        Decoder decoder = new Decoder();
        byte[] buf = new byte[64 * 1024];
        int n;
        while ((n = in.read(buf)) > 0) {
            decoder.feed(buf, 0, n, out);
            if (counter != null) counter.onBytes(decoder.written());
        }
        decoder.finish(out);
        if (counter != null) counter.onBytes(decoder.written());
        return decoder.written();
    }
}
