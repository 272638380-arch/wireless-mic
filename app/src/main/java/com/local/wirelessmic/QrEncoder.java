package com.local.wirelessmic;

/**
 * 精简 QR 码生成器（byte mode, 纠错级别 M/L）—— 基于 Nayuki 的公共领域算法改写。
 * 只用于把局域网 URL 编码成二维码，够用即可。
 */
public final class QrEncoder {

    /** 生成一个 NxN 的布尔矩阵，true=黑块。 */
    public static boolean[] encode(String text, int ecl) {
        byte[] data = text.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        int version = 1;
        while (version <= 40 && data.length + 2 > dataCapacity(version, ecl)) version += 1;
        if (version > 40) throw new IllegalArgumentException("数据太长");
        return encodeSegments(data, version, ecl);
    }

    private static boolean[] encodeSegments(byte[] data, int ver, int ecl) {
        int rawCodewords = getNumRawDataModules(ver) / 8;
        BitBuffer bb = new BitBuffer();
        bb.appendBits(0x4, 4); // byte mode
        bb.appendBits(data.length, numCharCountBits(ver));
        for (byte b : data) bb.appendBits(b & 0xFF, 8);

        int numEcc = numEccCodewords(ver, ecl);
        int numBlocks = getNumBlocks(ver, ecl);
        int shortBlockLen = rawCodewords / numBlocks - numEcc;
        int dataCodewords = rawCodewords - numEcc;

        // 结束符 + 补齐到字节边界 + 标准填充字节 0xEC/0x11
        bb.appendBits(0, Math.min(4, dataCodewords * 8 - bb.length()));
        while (bb.length() % 8 != 0) bb.appendBits(0, 1);
        for (int pad = 0; bb.length() < dataCodewords * 8; pad++)
            bb.appendBits(pad % 2 == 0 ? 0xEC : 0x11, 8);

        int[][] blocks = new int[numBlocks][];
        int k = 0;
        for (int i = 0; i < numBlocks; i++) {
            int len = shortBlockLen + (i >= numBlocks - getNumShortBlocks(ver, ecl) ? 1 : 0);
            blocks[i] = new int[len];
            for (int j = 0; j < len; j++) {
                int val = 0;
                for (int b = 0; b < 8; b++) val = (val << 1) | bb.getBit(k++);
                blocks[i][j] = val;
            }
        }
        // 纠错码
        int[][] ecc = new int[numBlocks][];
        for (int i = 0; i < numBlocks; i++) ecc[i] = reedSolomonComputeRemainder(blocks[i], numEcc);

        // 交织
        BitBuffer result = new BitBuffer();
        for (int i = 0; i < blocks[0].length; i++) {
            for (int[] block : blocks) result.appendBits(block[i], 8);
        }
        for (int i = 0; i < numEcc; i++) {
            for (int[] e : ecc) result.appendBits(e[i], 8);
        }
        int size = ver * 4 + 17;
        boolean[] modules = new boolean[size * size];
        boolean[] isFunction = new boolean[size * size];
        drawFunctionPatterns(modules, isFunction, ver);
        drawCodewords(modules, isFunction, ver, result);
        applyMask(modules, isFunction, ver, 0);
        return modules;
    }

    // ---- 容量表（byte mode，各版本 L/M 的最多字节数） ----
    private static int dataCapacity(int ver, int ecl) {
        // 取 M 与 L 的容量，够用即可
        int[] capL = {0,17,32,53,78,106,134,154,192,230,271,321,367,425,458,520,586,644,718,792,858,929,1003,1091,1171,1273,1367,1465,1528,1628,1732,1840,1952,2068,2188,2303,2431,2563,2699,2809,2953};
        int[] capM = {0,14,26,42,62,84,106,122,152,180,213,251,287,331,362,412,450,504,560,624,666,711,779,857,911,997,1059,1125,1190,1264,1370,1452,1538,1628,1722,1809,1911,1989,2099,2213};
        return ecl == 0 ? capL[ver] : capM[ver];
    }

    private static int numEccCodewords(int ver, int ecl) {
        int[][] ecc = {
            {0,7,10,15,20,26,18,20,24,30,18,20,24,26,30,22,24,28,30,28,28,28,30,30,26,28,30,30,30,30,30,30,30,30,30,30,30,30,30,30,30},
            {0,10,16,26,18,24,16,18,22,22,26,30,22,22,24,24,28,28,26,26,26,26,28,28,28,28,28,28,28,28,28,28,28,28,28,28,28,28,28,28,28}
        };
        return ecl == 0 ? ecc[0][ver] : ecc[1][ver];
    }

    private static int getNumShortBlocks(int ver, int ecl) {
        int[][] table = {
            {0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0},
            {0,0,0,0,1,0,0,0,0,0,0,0,0,1,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0}
        };
        return ecl == 0 ? table[0][ver] : table[1][ver];
    }

    private static int getNumBlocks(int ver, int ecl) {
        int[][] table = {
            {0,1,1,1,1,1,2,2,2,2,4,4,4,4,4,6,6,6,6,7,8,8,9,9,10,12,12,12,13,14,15,16,17,18,19,19,20,21,22,24,25},
            {0,1,1,1,2,2,4,4,4,5,5,5,8,9,9,10,10,11,13,14,16,17,17,18,20,21,23,25,26,28,29,31,33,35,37,38,40,43,45,47,49}
        };
        return ecl == 0 ? table[0][ver] : table[1][ver];
    }

    private static int numCharCountBits(int ver) {
        int group = ver <= 9 ? 0 : (ver <= 26 ? 1 : 2);
        return new int[]{8, 16, 16}[group];
    }

    private static int getNumRawDataModules(int ver) {
        int result = (16 * ver + 128) * ver + 64;
        if (ver >= 2) {
            int numAlign = ver / 7 + 2;
            result -= (25 * numAlign - 10) * numAlign - 55;
            if (ver >= 7) result -= 36;
        }
        return result;
    }

    // ---- 绘制 ----
    private static void drawFunctionPatterns(boolean[] modules, boolean[] isFunc, int ver) {
        int size = ver * 4 + 17;
        // 计时图案
        for (int i = 0; i < size; i++) {
            setFunc(modules, isFunc, 6, i, i % 2 == 0);
            setFunc(modules, isFunc, i, 6, i % 2 == 0);
        }
        // 定位图案
        drawFinder(modules, isFunc, 3, 3);
        drawFinder(modules, isFunc, size - 4, 3);
        drawFinder(modules, isFunc, 3, size - 4);
        // 对齐图案
        int numAlign = ver / 7 + 2;
        int step = ver == 32 ? 26 : (ver - 4) / (numAlign * 2 - 2) * 2 + 2;
        int[] alignPos = new int[numAlign];
        alignPos[0] = 6;
        for (int i = numAlign - 1; i >= 1; i--) alignPos[i] = size - 7 - (numAlign - 1 - i) * step;
        for (int i = 0; i < numAlign; i++) {
            for (int j = 0; j < numAlign; j++) {
                if ((i == 0 && j == 0) || (i == 0 && j == numAlign - 1) || (i == numAlign - 1 && j == 0)) continue;
                drawAlign(modules, isFunc, alignPos[i], alignPos[j]);
            }
        }
        // 版本信息
        if (ver >= 7) drawVersion(modules, isFunc, ver);
        // 格式信息（掩码 0）
        drawFormat(modules, isFunc, 0, 0);
    }

    private static void drawFinder(boolean[] m, boolean[] f, int x, int y) {
        for (int dy = -4; dy <= 4; dy++) {
            for (int dx = -4; dx <= 4; dx++) {
                int dist = Math.max(Math.abs(dx), Math.abs(dy));
                setFunc(m, f, x + dx, y + dy, dist != 2 && dist != 4);
            }
        }
    }

    private static void drawAlign(boolean[] m, boolean[] f, int x, int y) {
        for (int dy = -2; dy <= 2; dy++) {
            for (int dx = -2; dx <= 2; dx++) {
                setFunc(m, f, x + dx, y + dy, Math.max(Math.abs(dx), Math.abs(dy)) != 1);
            }
        }
    }

    private static void drawFormat(boolean[] m, boolean[] f, int ecl, int mask) {
        int size = (int) Math.round(Math.sqrt(m.length));
        int data = (ecl == 0 ? 1 : 0) << 3 | mask; // ecl: L=01, M=00
        int rem = data;
        for (int i = 0; i < 10; i++) rem = (rem << 1) ^ ((rem >>> 9) * 0x537);
        int bits = ((data << 10) | rem) ^ 0x5412;
        for (int i = 0; i <= 5; i++) setFunc(m, f, 8, i, getBit(bits, i));
        setFunc(m, f, 8, 7, getBit(bits, 6));
        setFunc(m, f, 8, 8, getBit(bits, 7));
        setFunc(m, f, 7, 8, getBit(bits, 8));
        for (int i = 9; i < 15; i++) setFunc(m, f, 14 - i, 8, getBit(bits, i));
        for (int i = 0; i < 8; i++) setFunc(m, f, size - 1 - i, 8, getBit(bits, i));
        for (int i = 8; i < 15; i++) setFunc(m, f, 8, size - 15 + i, getBit(bits, i));
        setFunc(m, f, 8, size - 8, true);
    }

    private static void drawVersion(boolean[] m, boolean[] f, int ver) {
        int rem = ver;
        for (int i = 0; i < 12; i++) rem = (rem << 1) ^ ((rem >>> 11) * 0x1F25);
        int bits = (ver << 12) | rem;
        int size = (int) Math.round(Math.sqrt(m.length));
        for (int i = 0; i < 18; i++) {
            boolean bit = getBit(bits, i);
            int a = size - 11 + i % 3, b = i / 3;
            setFunc(m, f, a, b, bit);
            setFunc(m, f, b, a, bit);
        }
    }

    private static void setFunc(boolean[] m, boolean[] f, int x, int y, boolean dark) {
        int size = (int) Math.round(Math.sqrt(m.length));
        if (x < 0 || y < 0 || x >= size || y >= size) return;
        int idx = y * size + x;
        m[idx] = dark;
        f[idx] = true;
    }

    private static boolean getBit(int x, int i) { return ((x >>> i) & 1) != 0; }

    private static void drawCodewords(boolean[] modules, boolean[] isFunc, int ver, BitBuffer data) {
        int size = (int) Math.round(Math.sqrt(modules.length));
        int i = 0; // bit index in data
        for (int right = size - 1; right >= 1; right -= 2) {
            if (right == 6) right = 5;
            for (int vert = 0; vert < size; vert++) {
                for (int j = 0; j < 2; j++) {
                    int x = right - j;
                    boolean upward = ((right + 1) & 2) == 0;
                    int y = upward ? size - 1 - vert : vert;
                    if (!isFunc[y * size + x] && i < data.length()) {
                        modules[y * size + x] = data.getBit(i++) != 0;
                    }
                }
            }
        }
    }

    private static void applyMask(boolean[] m, boolean[] f, int ver, int mask) {
        int size = (int) Math.round(Math.sqrt(m.length));
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                if (f[y * size + x]) continue;
                boolean invert;
                switch (mask) {
                    case 0: invert = (x + y) % 2 == 0; break;
                    case 1: invert = y % 2 == 0; break;
                    case 2: invert = x % 3 == 0; break;
                    case 3: invert = (x + y) % 3 == 0; break;
                    default: invert = (x + y) % 2 == 0;
                }
                if (invert) m[y * size + x] = !m[y * size + x];
            }
        }
    }

    // ---- Reed-Solomon ----
    /** 生成 GF(256) 上的 Reed-Solomon 除式（生成多项式系数）。 */
    private static int[] reedSolomonComputeDivisor(int degree) {
        int[] result = new int[degree];
        result[degree - 1] = 1;
        int root = 1;
        for (int i = 0; i < degree; i++) {
            for (int j = 0; j < result.length; j++) {
                result[j] = reedSolomonMultiply(result[j], root);
                if (j + 1 < result.length) result[j] ^= result[j + 1];
            }
            root = reedSolomonMultiply(root, 0x02);
        }
        return result;
    }

    private static int[] reedSolomonComputeRemainder(int[] data, int degree) {
        int[] divisor = reedSolomonComputeDivisor(degree);
        int[] result = new int[degree];
        for (int b : data) {
            int factor = b ^ (result[0] & 0xFF);
            System.arraycopy(result, 1, result, 0, result.length - 1);
            result[result.length - 1] = 0;
            for (int i = 0; i < result.length; i++)
                result[i] ^= reedSolomonMultiply(divisor[i] & 0xFF, factor);
        }
        return result;
    }

    private static int reedSolomonMultiply(int x, int y) {
        int z = 0;
        for (int i = 7; i >= 0; i--) {
            z = (z << 1) ^ ((z >>> 7) * 0x11D);
            z ^= ((y >>> i) & 1) * x;
        }
        return z;
    }

    private static final class BitBuffer {
        private final java.util.ArrayList<Integer> bits = new java.util.ArrayList<>();
        void appendBits(int val, int len) {
            for (int i = len - 1; i >= 0; i--) bits.add((val >>> i) & 1);
        }
        int getBit(int i) { return bits.get(i); }
        int length() { return bits.size(); }
    }
}
