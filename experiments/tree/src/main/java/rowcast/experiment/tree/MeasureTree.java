package rowcast.experiment.tree;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.function.Supplier;
import java.util.stream.IntStream;
import rowcast.index.BPlusTree;
import rowcast.index.KeyRange;
import rowcast.index.TreeChecker;
import rowcast.row.RowAddress;
import rowcast.row.RowStore;
import rowcast.row.Value;
import rowcast.storage.BufferPool;
import rowcast.storage.MemoryStorage;
import rowcast.storage.PageSpace;
import rowcast.storage.Storage;
import rowcast.trace.Trace;
import rowcast.trace.TraceEvent;

/**
 * Counts pages, not time, so every run gives the same numbers and the parts can run side by side.
 * The table has an id that grows with every row and a number in no particular order, and an index
 * on each. So one index gets its keys in order and the other at random. Other orders are measured
 * on an index alone.
 */
public final class MeasureTree {
    private static final long SEED = 20261226;
    private static final int LOOKUPS = 100_000;
    private static final int POOL = 100;

    private MeasureTree() {}

    /** Counts what a pool reads and writes. */
    private static final class Counter {
        long reads;
        long writes;
        final Trace trace =
                Trace.to(event -> {
                    if (event instanceof TraceEvent.PageRead) reads++;
                    if (event instanceof TraceEvent.PageWrite) writes++;
                });
    }

    /** One table with its two indexes, saved in storage so that any pool can open it. */
    private record Shop(Storage storage, int table, int byId, int byNumber, int[] numbers) {}

    public static void main(String[] args) {
        int[] sizes = {1_000, 100_000, 1_000_000};
        List<Supplier<String>> parts = new ArrayList<>();
        for (int size : sizes) parts.add(() -> shop(size));
        for (int size : new int[] {100_000, 1_000_000}) {
            parts.add(() -> building(size, "in order", inOrder(size)));
            parts.add(() -> building(size, "at random", shuffled(size)));
        }
        for (int places : new int[] {1, 10, 100}) {
            String how = "up to " + places + " places late";
            parts.add(() -> building(1_000_000, how, late(1_000_000, 100, places)));
        }
        String few = "in order, but 1% of them up to 100 places late";
        parts.add(() -> building(1_000_000, few, late(1_000_000, 1, 100)));
        parts.add(() -> building(1_000_000, "from high to low", falling(1_000_000)));
        parts.add(MeasureTree::randomAfterOrder);
        parts.add(MeasureTree::backAndForth);
        for (int length : new int[] {10, 100, 640}) parts.add(() -> textKeys(length));
        parts.add(MeasureTree::deleting);
        parts.parallelStream().map(Supplier::get).toList().forEach(System.out::println);
    }

    private static int[] inOrder(int size) {
        return IntStream.range(0, size).toArray();
    }

    private static int[] shuffled(int size) {
        var random = new Random(SEED);
        int[] numbers = inOrder(size);
        for (int i = size - 1; i > 0; i--) {
            int j = random.nextInt(i + 1);
            int number = numbers[i];
            numbers[i] = numbers[j];
            numbers[j] = number;
        }
        return numbers;
    }

    private static int[] falling(int size) {
        return IntStream.range(0, size).map(i -> size - 1 - i).toArray();
    }

    /**
     * Keys almost in order, as when several programs take a number and then insert at their own
     * speed: this share of the keys comes later than its turn, by at most the given places.
     */
    private static int[] late(int size, int percent, int places) {
        var random = new Random(SEED);
        long[] turns = new long[size]; // When a key comes, then the key, so sorting orders them.
        // A key that waits comes after the one whose turn it takes: hence twice the place, plus 1.
        for (int i = 0; i < size; i++) {
            int wait = random.nextInt(100) < percent ? random.nextInt(places + 1) : 0;
            turns[i] = 2L * (i + wait) + (wait > 0 ? 1 : 0) << 32 | i;
        }
        Arrays.sort(turns);
        return Arrays.stream(turns).mapToInt(turn -> (int) turn).toArray();
    }

    private static Shop build(int size) {
        var storage = new MemoryStorage();
        var pool = new BufferPool(storage, 50_000, Trace.OFF); // Everything fits: only setup.
        var space = new PageSpace(pool, Trace.OFF);
        var table = RowStore.create(space, Trace.OFF);
        var byId = BPlusTree.create(space, Trace.OFF);
        var byNumber = BPlusTree.create(space, Trace.OFF);
        int[] numbers = shuffled(size);
        for (int i = 0; i < size; i++) {
            var name = new Value.Text("customer " + i + " of a small shop");
            var id = new Value.Int(i);
            var number = new Value.Int(numbers[i]);
            RowAddress address = table.insert(1, List.of(id, number, name));
            byId.insert(id, address);
            byNumber.insert(number, address);
        }
        pool.flush();
        return new Shop(storage, table.firstPage(), byId.root(), byNumber.root(), numbers);
    }

    private static String shop(int size) {
        Shop shop = build(size);
        var out = new StringBuilder(String.format("%n== %,d rows%n", size));
        var space = new PageSpace(new BufferPool(shop.storage, 1, Trace.OFF), Trace.OFF);
        int tablePages = new RowStore(space, shop.table, Trace.OFF).pages().size();
        line(out, "table: %,d pages, read by every full scan", tablePages);
        line(out, "index filled in order:  %s", shape(new BPlusTree(space, shop.byId, Trace.OFF)));
        line(
                out,
                "index filled at random: %s",
                shape(new BPlusTree(space, shop.byNumber, Trace.OFF)));
        for (int frames : new int[] {1, POOL}) {
            lookups(out, shop, shop.byId, "in order", frames, size);
            lookups(out, shop, shop.byNumber, "at random", frames, size);
        }
        for (int percent : new int[] {1, 10, 100, 1_000, 10_000}) {
            int rows = (int) ((long) size * percent / 10_000);
            if (rows < 10) continue;
            range(out, shop, shop.byId, "in the table's order", rows, tablePages);
            range(out, shop, shop.byNumber, "in no order", rows, tablePages);
        }
        return out.toString();
    }

    private static void lookups(
            StringBuilder out, Shop shop, int root, String filled, int frames, int size) {
        var counter = new Counter();
        var space = new PageSpace(new BufferPool(shop.storage, frames, counter.trace), Trace.OFF);
        var tree = new BPlusTree(space, root, Trace.OFF);
        var table = new RowStore(space, shop.table, Trace.OFF);
        var random = new Random(SEED);
        long inIndex = 0;
        long inTable = 0;
        for (int i = 0; i < LOOKUPS; i++) {
            long before = counter.reads;
            var found = tree.find(new Value.Int(random.nextInt(size)));
            long between = counter.reads;
            if (found.size() != 1) throw new IllegalStateException("lookup found " + found);
            table.read(found.getFirst());
            inIndex += between - before;
            inTable += counter.reads - between;
        }
        line(
                out,
                "%,d lookups, index filled %s, pool of %d: %.2f reads in the index, %.2f for the row",
                LOOKUPS,
                filled,
                frames,
                (double) inIndex / LOOKUPS,
                (double) inTable / LOOKUPS);
    }

    /** Fetches this many rows with neighbouring keys, as WHERE number BETWEEN a AND b would. */
    private static void range(
            StringBuilder out, Shop shop, int root, String order, int rows, int tablePages) {
        var counter = new Counter();
        var space = new PageSpace(new BufferPool(shop.storage, POOL, counter.trace), Trace.OFF);
        var tree = new BPlusTree(space, root, Trace.OFF);
        var table = new RowStore(space, shop.table, Trace.OFF);
        long before = counter.reads;
        var cursor = tree.scan(KeyRange.between(new Value.Int(0), new Value.Int((long) rows - 1)));
        int found = 0;
        while (cursor.next()) {
            table.read(cursor.row());
            found++;
        }
        if (found != rows) throw new IllegalStateException("range found " + found);
        long reads = counter.reads - before;
        line(
                out,
                "range of %,d rows, %s: %,d reads, %.2f times a full scan",
                rows,
                order,
                reads,
                (double) reads / tablePages);
    }

    /** What inserting costs when the index does not fit into the pool. */
    private static String building(int size, String how, int[] keys) {
        var counter = new Counter();
        var pool = new BufferPool(new MemoryStorage(), POOL, counter.trace);
        var tree = BPlusTree.create(new PageSpace(pool, Trace.OFF), Trace.OFF);
        for (int i = 0; i < size; i++) {
            tree.insert(new Value.Int(keys[i]), new RowAddress(1 + i / 60, i % 60));
        }
        pool.flush();
        return String.format(
                "inserting %,d keys %s, pool of %d: %,d reads, %,d writes; %s",
                size, how, POOL, counter.reads, counter.writes, shape(tree));
    }

    /** Full leaves have no room for keys that come between the others later. */
    private static String randomAfterOrder() {
        int size = 1_000_000;
        var counter = new Counter();
        var pool = new BufferPool(new MemoryStorage(), POOL, counter.trace);
        var tree = BPlusTree.create(new PageSpace(pool, Trace.OFF), Trace.OFF);
        for (int i = 0; i < size; i++) {
            tree.insert(new Value.Int(2L * i), new RowAddress(1 + i / 60, i % 60));
        }
        pool.flush();
        var out = new StringBuilder(String.format("%n== In order first, then between%n"));
        line(out, "1,000,000 even keys in order: %s", shape(tree));
        int[] places = shuffled(size);
        int added = 0;
        for (int percent : new int[] {1, 10, 50}) {
            for (; added < size / 100 * percent; added++) {
                var row = new RowAddress(100_000 + added / 60, added % 60);
                tree.insert(new Value.Int(2L * places[added] + 1), row);
            }
            line(out, "and %,d odd keys at random: %s", added, shape(tree));
        }
        return out.toString();
    }

    /** Adds the next key and takes it out again, 100 times at every filling of the last leaf. */
    private static String backAndForth() {
        var splits = new int[1];
        var trace = Trace.to(event -> splits[0] += event instanceof TraceEvent.TreeSplit ? 1 : 0);
        var pool = new BufferPool(new MemoryStorage(), POOL, Trace.OFF);
        var tree = BPlusTree.create(new PageSpace(pool, Trace.OFF), trace);
        for (int i = 0; i < 10_000; i++) tree.insert(new Value.Int(i), new RowAddress(1, 0));
        int most = 0;
        for (int i = 10_000; i < 10_500; i++) {
            var key = new Value.Int(i);
            var row = new RowAddress(1, 0);
            splits[0] = 0;
            for (int round = 0; round < 100; round++) {
                tree.insert(key, row);
                tree.delete(key, row);
            }
            most = Math.max(most, splits[0]);
            tree.insert(key, row);
        }
        return "adding the next key and deleting it, 100 times: at most " + most + " splits";
    }

    private static String textKeys(int length) {
        var pool = new BufferPool(new MemoryStorage(), 50_000, Trace.OFF);
        var tree = BPlusTree.create(new PageSpace(pool, Trace.OFF), Trace.OFF);
        int[] keys = shuffled(100_000);
        for (int i = 0; i < keys.length; i++) {
            String key = String.format(Locale.ROOT, "%0" + length + "d", keys[i]);
            tree.insert(new Value.Text(key), new RowAddress(1 + i / 60, i % 60));
        }
        return "100,000 text keys of " + length + " bytes, at random: " + shape(tree);
    }

    private static String deleting() {
        var pool = new BufferPool(new MemoryStorage(), 50_000, Trace.OFF);
        var space = new PageSpace(pool, Trace.OFF);
        var tree = BPlusTree.create(space, Trace.OFF);
        int[] keys = shuffled(1_000_000);
        for (int i = 0; i < keys.length; i++) {
            tree.insert(new Value.Int(keys[i]), new RowAddress(1 + i / 60, i % 60));
        }
        var out = new StringBuilder(String.format("%n== Deleting at random%n"));
        line(out, "1,000,000 keys: %s", shape(tree));
        int deleted = 0;
        for (int percent : new int[] {50, 90, 99}) {
            for (; deleted < keys.length / 100 * percent; deleted++) {
                var row = new RowAddress(1 + deleted / 60, deleted % 60);
                tree.delete(new Value.Int(keys[deleted]), row);
            }
            line(
                    out,
                    "%d%% deleted: %s, file %,d pages, %,d of them free",
                    percent,
                    shape(tree),
                    pool.pageCount(),
                    space.freePages().size());
        }
        return out.toString();
    }

    private static String shape(BPlusTree tree) {
        var report = TreeChecker.check(tree);
        return String.format(
                "height %d, %,d pages, leaves %.1f%% full, %.1f keys per leaf",
                report.height(),
                report.pages().size(),
                100 * report.leafFill(),
                (double) report.entries() / report.leaves());
    }

    private static void line(StringBuilder out, String format, Object... values) {
        out.append("  ").append(String.format(format, values)).append(System.lineSeparator());
    }
}
