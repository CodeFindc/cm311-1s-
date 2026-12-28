package eu.chainfire.supersu;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * Minimal pure-Java Byte-mode QR Code generator (Versions 1..4, Error Correction Level L).
 * Encodes short LAN URLs (up to 78 UTF-8 bytes) without any external library dependency.
 */
public final class QrCodeGenerator {

    private static final int[] VERSION_DATA_BYTES = {0, 19, 34, 55, 80};
    private static final int[] VERSION_EC_BYTES = {0, 7, 10, 15, 20};
    private static final int[] ALIGN_POS = {0, 0, 18, 22, 26};

    private QrCodeGenerator() {}

    public static boolean[][] encode(String text) {
        byte[] data = text.getBytes(StandardCharsets.UTF_8);
        int version = selectVersion(data.length);
        int size = 17 + version * 4;
        int totalDataBytes = VERSION_DATA_BYTES[version];
        int ecBytes = VERSION_EC_BYTES[version];

        // 1. Build bit stream: Mode 0100 (Byte), 8-bit length, payload, terminator, pad bytes.
        int[] codewords = new int[totalDataBytes];
        int bitPos = 0;
        bitPos = appendBits(codewords, bitPos, 0x4, 4);
        bitPos = appendBits(codewords, bitPos, data.length, 8);
        for (byte b : data) {
            bitPos = appendBits(codewords, bitPos, b & 0xFF, 8);
        }
        int maxBits = totalDataBytes * 8;
        int term = Math.min(4, maxBits - bitPos);
        bitPos = appendBits(codewords, bitPos, 0, term);
        if ((bitPos & 7) != 0) {
            bitPos += 8 - (bitPos & 7);
        }
        int padIdx = 0;
        while (bitPos < maxBits) {
            bitPos = appendBits(codewords, bitPos, (padIdx++ & 1) == 0 ? 0xEC : 0x11, 8);
        }

        // 2. Compute Reed-Solomon ECC over GF(256) with primitive poly 0x11D.
        int[] ec = computeReedSolomon(codewords, ecBytes);
        int[] all = new int[totalDataBytes + ecBytes];
        System.arraycopy(codewords, 0, all, 0, totalDataBytes);
        System.arraycopy(ec, 0, all, totalDataBytes, ecBytes);

        // 3. Place function patterns.
        boolean[][] modules = new boolean[size][size];
        boolean[][] isFunction = new boolean[size][size];
        drawFinder(modules, isFunction, 0, 0);
        drawFinder(modules, isFunction, size - 7, 0);
        drawFinder(modules, isFunction, 0, size - 7);
        drawTiming(modules, isFunction, size);
        if (ALIGN_POS[version] > 0) {
            drawAlignment(modules, isFunction, ALIGN_POS[version], ALIGN_POS[version]);
        }
        // Dark module
        modules[size - 8][8] = true;
        isFunction[size - 8][8] = true;
        reserveFormatBits(isFunction, size);

        // 4. Place data + EC bits in zigzag order.
        placeDataBits(modules, isFunction, all, size);

        // 5. Apply mask 0 ((r + c) % 2 == 0) and write format info (EC Level L = 01, mask 0 = 000).
        // Format bits for EC=L(01), mask=0(000) -> 0x77C4 (15 bits).
        for (int r = 0; r < size; r++) {
            for (int c = 0; c < size; c++) {
                if (!isFunction[r][c] && ((r + c) & 1) == 0) {
                    modules[r][c] = !modules[r][c];
                }
            }
        }
        writeFormatBits(modules, size, 0x77C4);
        return modules;
    }

    private static int selectVersion(int byteLen) {
        // Need 4 + 8 + byteLen*8 bits <= totalDataBytes*8 -> byteLen + 2 <= totalDataBytes
        for (int v = 1; v <= 4; v++) {
            if (byteLen + 2 <= VERSION_DATA_BYTES[v]) {
                return v;
            }
        }
        throw new IllegalArgumentException("URL too long for QR v1-v4: " + byteLen + " bytes");
    }

    private static int appendBits(int[] buf, int bitPos, int value, int count) {
        for (int i = count - 1; i >= 0; i--) {
            int bit = (value >>> i) & 1;
            if (bit != 0) {
                buf[bitPos >>> 3] |= (1 << (7 - (bitPos & 7)));
            }
            bitPos++;
        }
        return bitPos;
    }

    private static int[] computeReedSolomon(int[] data, int ecCount) {
        int[] gen = new int[ecCount + 1];
        gen[0] = 1;
        int root = 1;
        for (int i = 0; i < ecCount; i++) {
            for (int j = i + 1; j >= 1; j--) {
                gen[j] = gen[j] ^ gfMul(gen[j - 1], root);
            }
            root = gfMul(root, 2);
        }
        int[] rem = new int[ecCount];
        for (int d : data) {
            int factor = d ^ rem[0];
            System.arraycopy(rem, 1, rem, 0, ecCount - 1);
            rem[ecCount - 1] = 0;
            for (int j = 0; j < ecCount; j++) {
                rem[j] ^= gfMul(gen[j + 1], factor);
            }
        }
        return rem;
    }

    private static int gfMul(int a, int b) {
        int res = 0;
        for (int i = 0; i < 8; i++) {
            if ((b & 1) != 0) {
                res ^= a;
            }
            boolean hi = (a & 0x80) != 0;
            a = (a << 1) & 0xFF;
            if (hi) {
                a ^= 0x1D;
            }
            b >>>= 1;
        }
        return res;
    }

    private static void drawFinder(boolean[][] m, boolean[][] fn, int row, int col) {
        int size = m.length;
        for (int dr = -1; dr <= 7; dr++) {
            for (int dc = -1; dc <= 7; dc++) {
                int r = row + dr;
                int c = col + dc;
                if (r < 0 || r >= size || c < 0 || c >= size) {
                    continue;
                }
                fn[r][c] = true;
                boolean border = (dr == 0 || dr == 6 || dc == 0 || dc == 6) && dr >= 0 && dr <= 6 && dc >= 0 && dc <= 6;
                boolean center = dr >= 2 && dr <= 4 && dc >= 2 && dc <= 4;
                m[r][c] = border || center;
            }
        }
    }

    private static void drawTiming(boolean[][] m, boolean[][] fn, int size) {
        for (int i = 8; i < size - 8; i++) {
            m[6][i] = (i & 1) == 0;
            fn[6][i] = true;
            m[i][6] = (i & 1) == 0;
            fn[i][6] = true;
        }
    }

    private static void drawAlignment(boolean[][] m, boolean[][] fn, int cr, int cc) {
        for (int dr = -2; dr <= 2; dr++) {
            for (int dc = -2; dc <= 2; dc++) {
                int r = cr + dr;
                int c = cc + dc;
                fn[r][c] = true;
                int dist = Math.max(Math.abs(dr), Math.abs(dc));
                m[r][c] = (dist != 1);
            }
        }
    }

    private static void reserveFormatBits(boolean[][] fn, int size) {
        for (int i = 0; i <= 8; i++) {
            fn[8][i] = true;
            fn[i][8] = true;
        }
        for (int i = size - 8; i < size; i++) {
            fn[8][i] = true;
            fn[i][8] = true;
        }
    }

    private static void placeDataBits(boolean[][] m, boolean[][] fn, int[] codewords, int size) {
        int bitIdx = 0;
        int totalBits = codewords.length * 8;
        boolean upward = true;
        for (int col = size - 1; col >= 1; col -= 2) {
            if (col == 6) {
                col--;
            }
            for (int step = 0; step < size; step++) {
                int r = upward ? (size - 1 - step) : step;
                for (int dx = 0; dx < 2; dx++) {
                    int c = col - dx;
                    if (!fn[r][c]) {
                        boolean bit = false;
                        if (bitIdx < totalBits) {
                            bit = ((codewords[bitIdx >>> 3] >>> (7 - (bitIdx & 7))) & 1) != 0;
                            bitIdx++;
                        }
                        m[r][c] = bit;
                    }
                }
            }
            upward = !upward;
        }
    }

    private static void writeFormatBits(boolean[][] m, int size, int formatBits) {
        for (int i = 0; i <= 5; i++) {
            m[8][i] = ((formatBits >>> (14 - i)) & 1) != 0;
        }
        m[8][7] = ((formatBits >>> 8) & 1) != 0;
        m[8][8] = ((formatBits >>> 7) & 1) != 0;
        m[7][8] = ((formatBits >>> 6) & 1) != 0;
        for (int i = 9; i < 15; i++) {
            m[14 - i][8] = ((formatBits >>> (14 - i)) & 1) != 0;
        }
        for (int i = 0; i < 8; i++) {
            m[8][size - 1 - i] = ((formatBits >>> i) & 1) != 0;
        }
        for (int i = 8; i < 15; i++) {
            m[size - 15 + i][8] = ((formatBits >>> i) & 1) != 0;
        }
    }
}
