package rowcast.experiment;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.CRC32;

/** Engine-shaped workloads. Each returns a checksum that must match on every platform. */
public final class Work {
    static final int PAGE = 4096;
    static final String[] NAMES = {"pages", "btree", "filter", "join", "network"};

    interface Storage {
        ByteBuffer page(int id);

        int allocate();
    }

    static final class MemoryStorage implements Storage {
        private final List<ByteBuffer> pages = new ArrayList<>();

        public ByteBuffer page(int id) {
            return pages.get(id);
        }

        public int allocate() {
            pages.add(ByteBuffer.allocate(PAGE));
            return pages.size() - 1;
        }
    }

    record Row(int id, String city, long amount, boolean paid) {
        long stableHash() {
            return id * 31L + city.hashCode() * 17L + amount + (paid ? 1 : 0);
        }
    }

    sealed interface Expr permits Col, Lit, Bin, Not {}

    record Col(int index) implements Expr {}

    record Lit(Object value) implements Expr {}

    record Bin(Op op, Expr left, Expr right) implements Expr {}

    record Not(Expr inner) implements Expr {}

    enum Op {
        AND,
        OR,
        LT,
        EQ,
        ADD
    }

    static long run(String name) {
        return switch (name) {
            case "pages" -> pages(100_000);
            case "btree" -> btree(100_000);
            case "filter" -> filter(300_000);
            case "join" -> join(200_000);
            case "network" -> network(1_000);
            default -> throw new IllegalArgumentException(name);
        };
    }

    static int next(int x) {
        x ^= x << 13;
        x ^= x >>> 17;
        x ^= x << 5;
        return x;
    }

    /**
     * Slotted pages: header [count:2][free:2], slots grow up, rows grow down. Then CRC and read
     * back.
     */
    static long pages(int rows) {
        var store = new MemoryStorage();
        int id = -1, seed = 42;
        ByteBuffer page = null;
        for (int i = 0; i < rows; i++) {
            seed = next(seed);
            byte[] row = encode(new Row(i, "city-" + (seed & 1023), seed * 31L, (seed & 1) == 0));
            if (page == null || page.getShort(2) - (4 + 2 * page.getShort(0)) < row.length + 2) {
                id = store.allocate();
                page = store.page(id);
                page.putShort(2, (short) PAGE);
            }
            int count = page.getShort(0), start = page.getShort(2) - row.length;
            page.put(start, row);
            page.putShort(4 + 2 * count, (short) start);
            page.putShort(0, (short) (count + 1));
            page.putShort(2, (short) start);
        }
        long sum = 0;
        for (int p = 0; p <= id; p++) {
            ByteBuffer b = store.page(p);
            var crc = new CRC32();
            crc.update(b.array(), 0, PAGE);
            sum = sum * 31 + crc.getValue();
            for (int s = 0; s < b.getShort(0); s++) {
                Row r = decode(b, b.getShort(4 + 2 * s));
                sum = sum * 31 + r.stableHash();
            }
        }
        return sum;
    }

    static byte[] encode(Row r) {
        byte[] city = r.city().getBytes(StandardCharsets.UTF_8);
        return ByteBuffer.allocate(15 + city.length)
                .putInt(r.id())
                .putLong(r.amount())
                .put((byte) (r.paid() ? 1 : 0))
                .putShort((short) city.length)
                .put(city)
                .array();
    }

    static Row decode(ByteBuffer b, int at) {
        byte[] city = new byte[b.getShort(at + 13)];
        b.get(at + 15, city);
        return new Row(
                b.getInt(at),
                new String(city, StandardCharsets.UTF_8),
                b.getLong(at + 4),
                b.get(at + 12) == 1);
    }

    /**
     * B+ tree on 4 KB pages, int key to int value: [leaf:2][count:2][link:4] then (key, value)
     * pairs.
     */
    static long btree(int n) {
        var tree = new Tree(new MemoryStorage());
        int seed = 7;
        for (int i = 0; i < n; i++) {
            seed = next(seed);
            tree.insert(seed, i);
        }
        long sum = 0;
        seed = 7;
        for (int i = 0; i < n; i++) {
            seed = next(seed);
            sum = sum * 31 + tree.find(seed);
        }
        return sum * 31 + tree.scanSum();
    }

    static final class Tree {
        static final int MAX = (PAGE - 8) / 8;
        final Storage store;
        int root;

        record Split(int key, int page) {}

        Tree(Storage store) {
            this.store = store;
            root = node(true);
        }

        int node(boolean leaf) {
            int id = store.allocate();
            store.page(id).putShort(0, (short) (leaf ? 1 : 0)).putInt(4, -1);
            return id;
        }

        static int slot(ByteBuffer b, int key) {
            int lo = 0, hi = b.getShort(2);
            while (lo < hi) {
                int mid = (lo + hi) >>> 1;
                if (b.getInt(8 + mid * 8) <= key) lo = mid + 1;
                else hi = mid;
            }
            return lo;
        }

        void insert(int key, int value) {
            Split s = insert(root, key, value);
            if (s != null) {
                int up = node(false);
                ByteBuffer b = store.page(up);
                b.putInt(4, root).putInt(8, s.key()).putInt(12, s.page()).putShort(2, (short) 1);
                root = up;
            }
        }

        Split insert(int id, int key, int value) {
            ByteBuffer b = store.page(id);
            int at = slot(b, key);
            if (b.getShort(0) == 0) {
                Split s = insert(at == 0 ? b.getInt(4) : b.getInt(12 + (at - 1) * 8), key, value);
                if (s == null) return null;
                key = s.key();
                value = s.page();
                at = slot(b, key);
            }
            int count = b.getShort(2);
            System.arraycopy(b.array(), 8 + at * 8, b.array(), 16 + at * 8, (count - at) * 8);
            b.putInt(8 + at * 8, key).putInt(12 + at * 8, value).putShort(2, (short) ++count);
            return count < MAX ? null : split(id, b, count);
        }

        Split split(int id, ByteBuffer b, int count) {
            boolean leaf = b.getShort(0) == 1;
            int mid = count / 2, key = b.getInt(8 + mid * 8), right = node(leaf);
            ByteBuffer r = store.page(right);
            int from = leaf ? mid : mid + 1;
            System.arraycopy(b.array(), 8 + from * 8, r.array(), 8, (count - from) * 8);
            r.putShort(2, (short) (count - from));
            r.putInt(4, leaf ? b.getInt(4) : b.getInt(12 + mid * 8));
            b.putShort(2, (short) mid);
            if (leaf) b.putInt(4, right);
            return new Split(key, right);
        }

        int find(int key) {
            ByteBuffer b = store.page(root);
            while (b.getShort(0) == 0) {
                int at = slot(b, key);
                b = store.page(at == 0 ? b.getInt(4) : b.getInt(12 + (at - 1) * 8));
            }
            int at = slot(b, key) - 1;
            return at >= 0 && b.getInt(8 + at * 8) == key ? b.getInt(12 + at * 8) : -1;
        }

        long scanSum() {
            int id = root;
            while (store.page(id).getShort(0) == 0) id = store.page(id).getInt(4);
            long sum = 0;
            while (id != -1) {
                ByteBuffer b = store.page(id);
                for (int i = 0; i < b.getShort(2); i++) sum = sum * 31 + b.getInt(8 + i * 8);
                id = b.getInt(4);
            }
            return sum;
        }
    }

    /** WHERE evaluated by a pattern-matching switch over a sealed tree, boxed values. */
    static long filter(int rows) {
        Expr where =
                new Bin(
                        Op.AND,
                        new Bin(Op.LT, new Bin(Op.ADD, new Col(0), new Lit(5L)), new Lit(1L << 29)),
                        new Not(new Bin(Op.EQ, new Col(1), new Lit("city-3"))));
        int seed = 99;
        long sum = 0;
        for (int i = 0; i < rows; i++) {
            seed = next(seed);
            Object[] row = {(long) seed, "city-" + (seed & 7)};
            if ((Boolean) eval(where, row)) sum = sum * 31 + (Long) row[0];
        }
        return sum;
    }

    static Object eval(Expr e, Object[] row) {
        return switch (e) {
            case Col(int i) -> row[i];
            case Lit(Object v) -> v;
            case Not(Expr inner) -> !(Boolean) eval(inner, row);
            case Bin(Op op, Expr l, Expr r) when op == Op.AND ->
                    (Boolean) eval(l, row) && (Boolean) eval(r, row);
            case Bin(Op op, Expr l, Expr r) -> {
                Object a = eval(l, row), b = eval(r, row);
                yield switch (op) {
                    case LT -> (Long) a < (Long) b;
                    case EQ -> a.equals(b);
                    case ADD -> (Long) a + (Long) b;
                    case OR -> (Boolean) a || (Boolean) b;
                    case AND -> throw new IllegalStateException();
                };
            }
        };
    }

    static long join(int rows) {
        Map<Long, List<Row>> build = new HashMap<>();
        int seed = 5;
        for (int i = 0; i < rows / 10; i++) {
            seed = next(seed);
            build.computeIfAbsent((long) (seed & 0xFFFF), k -> new ArrayList<>())
                    .add(new Row(i, "x", seed, true));
        }
        long sum = 0;
        for (int i = 0; i < rows; i++) {
            seed = next(seed);
            for (Row r : build.getOrDefault((long) (seed & 0xFFFF), List.of()))
                sum = sum * 31 + r.amount() + i;
        }
        return sum;
    }

    /** Three float layers, 64-128-64-1, as the row estimator would run them. */
    static long network(int predictions) {
        int[] sizes = {64, 128, 64, 1};
        float[][] w = new float[3][];
        int seed = 11;
        for (int l = 0; l < 3; l++) {
            w[l] = new float[sizes[l] * sizes[l + 1]];
            for (int i = 0; i < w[l].length; i++) {
                seed = next(seed);
                w[l][i] = seed / 2.1474836E9f * 0.2f;
            }
        }
        long sum = 0;
        for (int p = 0; p < predictions; p++) {
            float[] x = new float[64];
            for (int i = 0; i < 64; i++) {
                seed = next(seed);
                x[i] = seed / 2.1474836E9f;
            }
            for (int l = 0; l < 3; l++) {
                float[] y = new float[sizes[l + 1]];
                for (int o = 0; o < y.length; o++) {
                    float acc = 0;
                    for (int i = 0; i < x.length; i++) acc += x[i] * w[l][o * x.length + i];
                    y[o] = l < 2 ? Math.max(0, acc) : acc;
                }
                x = y;
            }
            sum = sum * 31 + Float.floatToIntBits(x[0]);
        }
        return sum;
    }
}
