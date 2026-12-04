package com.gathin.tvhome.airplay;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Apple binary property lists ("bplist00"), the bodies of AirPlay's /info and SETUP. Values map to Java as
 * Map&lt;String,Object&gt; (dict), List (array), String, Long (integer), Double (real), Boolean, byte[] (data).
 */
final class Plist {
    private Plist() {
    }

    // ---- reading ----

    static Object parse(byte[] b) {
        if (b == null || b.length < 40 || !new String(b, 0, 8, StandardCharsets.US_ASCII).equals("bplist00")) return null;
        int t = b.length - 32;
        int offSize = b[t + 6] & 0xff;
        int refSize = b[t + 7] & 0xff;
        int count = (int) be(b, t + 8, 8);
        int top = (int) be(b, t + 16, 8);
        int table = (int) be(b, t + 24, 8);
        int[] offsets = new int[count];
        for (int i = 0; i < count; i++) offsets[i] = (int) be(b, table + i * offSize, offSize);
        return new Reader(b, offsets, refSize).read(top, 0);
    }

    private static final class Reader {
        final byte[] b;
        final int[] offsets;
        final int refSize;

        Reader(byte[] b, int[] offsets, int refSize) {
            this.b = b;
            this.offsets = offsets;
            this.refSize = refSize;
        }

        Object read(int ref, int depth) {
            if (depth > 32 || ref < 0 || ref >= offsets.length) return null;
            int p = offsets[ref];
            int marker = b[p] & 0xff;
            int type = marker >> 4, info = marker & 0xf;
            switch (type) {
                case 0x0:
                    return info == 9 ? Boolean.TRUE : info == 8 ? Boolean.FALSE : null;
                case 0x1: {
                    int n = 1 << info;
                    if (n == 16) return be(b, p + 9, 8);   // 128-bit integer: the low 64 bits
                    long v = be(b, p + 1, n);
                    return v;
                }
                case 0x2: {
                    int n = 1 << info;
                    long bits = be(b, p + 1, n);
                    return n == 4 ? (double) Float.intBitsToFloat((int) bits) : Double.longBitsToDouble(bits);
                }
                case 0x3:
                    return Double.longBitsToDouble(be(b, p + 1, 8));
                case 0x4: {
                    int[] len = length(p, info);
                    byte[] out = new byte[len[0]];
                    System.arraycopy(b, len[1], out, 0, len[0]);
                    return out;
                }
                case 0x5: {
                    int[] len = length(p, info);
                    return new String(b, len[1], len[0], StandardCharsets.US_ASCII);
                }
                case 0x6: {
                    int[] len = length(p, info);
                    return new String(b, len[1], len[0] * 2, StandardCharsets.UTF_16BE);
                }
                case 0x8:
                    return be(b, p + 1, info + 1);   // UID
                case 0xA: {
                    int[] len = length(p, info);
                    List<Object> list = new ArrayList<>();
                    for (int i = 0; i < len[0]; i++)
                        list.add(read((int) be(b, len[1] + i * refSize, refSize), depth + 1));
                    return list;
                }
                case 0xD: {
                    int[] len = length(p, info);
                    Map<String, Object> map = new LinkedHashMap<>();
                    int values = len[1] + len[0] * refSize;
                    for (int i = 0; i < len[0]; i++) {
                        Object k = read((int) be(b, len[1] + i * refSize, refSize), depth + 1);
                        Object v = read((int) be(b, values + i * refSize, refSize), depth + 1);
                        if (k != null) map.put(k.toString(), v);
                    }
                    return map;
                }
                default:
                    return null;
            }
        }

        /** {count, start of the contents} */
        int[] length(int p, int info) {
            if (info != 0xf) return new int[]{info, p + 1};
            int n = 1 << (b[p + 1] & 0xf);
            return new int[]{(int) be(b, p + 2, n), p + 2 + n};
        }
    }

    private static long be(byte[] b, int p, int n) {
        long v = 0;
        for (int i = 0; i < n; i++) v = (v << 8) | (b[p + i] & 0xff);
        return v;
    }

    static long getLong(Map<String, Object> m, String key, long fallback) {
        Object v = m == null ? null : m.get(key);
        return v instanceof Long ? (Long) v : v instanceof Double ? (long) (double) (Double) v : fallback;
    }

    // ---- writing ----

    static byte[] write(Object root) {
        List<Object> objects = new ArrayList<>();
        flatten(root, objects);
        int refSize = objects.size() < 256 ? 1 : 2;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write('b');
        out.write('p');
        out.write('l');
        out.write('i');
        out.write('s');
        out.write('t');
        out.write('0');
        out.write('0');
        int[] offsets = new int[objects.size()];
        // Objects are numbered in the order flatten() met them; containers refer to their children by those numbers.
        int[] next = {0};
        Map<Object, Integer> ids = new java.util.IdentityHashMap<>();
        for (Object o : objects) ids.put(o, next[0]++);
        for (int i = 0; i < objects.size(); i++) {
            offsets[i] = out.size();
            writeObject(out, objects.get(i), ids, refSize);
        }
        int table = out.size();
        int offSize = table < 256 ? 1 : table < 65536 ? 2 : 4;
        for (int off : offsets) put(out, off, offSize);
        byte[] trailer = new byte[32];
        trailer[6] = (byte) offSize;
        trailer[7] = (byte) refSize;
        putLong(trailer, 8, objects.size());
        putLong(trailer, 16, 0);
        putLong(trailer, 24, table);
        out.write(trailer, 0, 32);
        return out.toByteArray();
    }

    /** Wraps values that may repeat (Long, Boolean, String) so each object gets its own identity. */
    private static final class Box {
        final Object v;

        Box(Object v) {
            this.v = v;
        }
    }

    @SuppressWarnings("unchecked")
    private static Object flatten(Object o, List<Object> objects) {
        if (o instanceof Map) {
            Map<String, Object> m = (Map<String, Object>) o;
            Object[] node = new Object[]{"dict", new ArrayList<Object>(), new ArrayList<Object>()};
            objects.add(node);
            for (Map.Entry<String, Object> e : m.entrySet()) {
                ((List<Object>) node[1]).add(flatten(e.getKey(), objects));
            }
            for (Map.Entry<String, Object> e : m.entrySet()) {
                ((List<Object>) node[2]).add(flatten(e.getValue(), objects));
            }
            return node;
        }
        if (o instanceof List) {
            Object[] node = new Object[]{"array", new ArrayList<Object>()};
            objects.add(node);
            for (Object v : (List<Object>) o) ((List<Object>) node[1]).add(flatten(v, objects));
            return node;
        }
        Box box = new Box(o);
        objects.add(box);
        return box;
    }

    @SuppressWarnings("unchecked")
    private static void writeObject(ByteArrayOutputStream out, Object o, Map<Object, Integer> ids, int refSize) {
        if (o instanceof Object[]) {
            Object[] node = (Object[]) o;
            if ("dict".equals(node[0])) {
                List<Object> keys = (List<Object>) node[1], values = (List<Object>) node[2];
                header(out, 0xD, keys.size());
                for (Object k : keys) put(out, ids.get(k), refSize);
                for (Object v : values) put(out, ids.get(v), refSize);
            } else {
                List<Object> items = (List<Object>) node[1];
                header(out, 0xA, items.size());
                for (Object v : items) put(out, ids.get(v), refSize);
            }
            return;
        }
        Object v = ((Box) o).v;
        if (v instanceof Boolean) {
            out.write((Boolean) v ? 0x09 : 0x08);
        } else if (v instanceof Integer || v instanceof Long) {
            long n = ((Number) v).longValue();
            if (n >= 0 && n < 256) {
                out.write(0x10);
                put(out, n, 1);
            } else if (n >= 0 && n < 65536) {
                out.write(0x11);
                put(out, n, 2);
            } else if (n >= 0 && n < 4294967296L) {
                out.write(0x12);
                put(out, n, 4);
            } else {
                out.write(0x13);
                put(out, n, 8);
            }
        } else if (v instanceof Double || v instanceof Float) {
            out.write(0x23);
            put(out, Double.doubleToLongBits(((Number) v).doubleValue()), 8);
        } else if (v instanceof byte[]) {
            byte[] d = (byte[]) v;
            header(out, 0x4, d.length);
            out.write(d, 0, d.length);
        } else {
            String s = String.valueOf(v);
            boolean ascii = true;
            for (int i = 0; i < s.length(); i++) if (s.charAt(i) > 127) ascii = false;
            if (ascii) {
                header(out, 0x5, s.length());
                byte[] d = s.getBytes(StandardCharsets.US_ASCII);
                out.write(d, 0, d.length);
            } else {
                header(out, 0x6, s.length());
                byte[] d = s.getBytes(StandardCharsets.UTF_16BE);
                out.write(d, 0, d.length);
            }
        }
    }

    private static void header(ByteArrayOutputStream out, int type, int count) {
        if (count < 15) {
            out.write((type << 4) | count);
        } else {
            out.write((type << 4) | 0xf);
            if (count < 256) {
                out.write(0x10);
                put(out, count, 1);
            } else if (count < 65536) {
                out.write(0x11);
                put(out, count, 2);
            } else {
                out.write(0x12);
                put(out, count, 4);
            }
        }
    }

    private static void put(ByteArrayOutputStream out, long v, int n) {
        for (int i = n - 1; i >= 0; i--) out.write((int) (v >> (8 * i)) & 0xff);
    }

    private static void putLong(byte[] b, int p, long v) {
        for (int i = 0; i < 8; i++) b[p + i] = (byte) (v >> (8 * (7 - i)));
    }
}
