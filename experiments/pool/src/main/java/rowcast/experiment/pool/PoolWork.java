package rowcast.experiment.pool;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import rowcast.row.RowAddress;
import rowcast.row.RowStore;
import rowcast.row.Value;
import rowcast.storage.Storage;

/**
 * The same work for the engine with and without a buffer pool, counted step by step. It uses only
 * what both versions have, because before/WithoutPool.java compiles it against the older engine.
 */
final class PoolWork {
    static final int ROWS = 50_000;
    static final int LOOKUPS = 100_000;
    static final int DELETES = 5_000;
    static final int SCANS = 3;
    private static final long SEED = 20261224;

    private PoolWork() {}

    /** One step: what it read and wrote, and how long it took including saving its changes. */
    record Step(String name, long reads, long writes, double ms) {}

    static List<Step> run(Counting storage, RowStore rows, Runnable save) {
        var random = new Random(SEED);
        var addresses = new ArrayList<RowAddress>();
        var steps = new ArrayList<Step>();
        steps.add(
                step(
                        "Insert 50,000 rows",
                        storage,
                        save,
                        () -> {
                            for (int i = 0; i < ROWS; i++) addresses.add(rows.insert(1, row(i)));
                        }));

        var popular = new ArrayList<RowAddress>();
        for (int i = 0; i < 100; i++) popular.add(addresses.get(random.nextInt(ROWS)));
        steps.add(
                step(
                        "100,000 lookups, 90% for 100 popular rows",
                        storage,
                        save,
                        () -> {
                            for (int i = 0; i < LOOKUPS; i++) {
                                var from = random.nextInt(10) > 0 ? popular : addresses;
                                rows.read(from.get(random.nextInt(from.size())));
                            }
                        }));
        steps.add(
                step(
                        "100,000 lookups, any row",
                        storage,
                        save,
                        () -> {
                            for (int i = 0; i < LOOKUPS; i++) {
                                rows.read(addresses.get(random.nextInt(ROWS)));
                            }
                        }));
        steps.add(
                step(
                        "3 full scans",
                        storage,
                        save,
                        () -> {
                            for (int i = 0; i < SCANS; i++) rows.forEach((address, row) -> {});
                        }));

        int[] order = random.ints(0, ROWS).distinct().limit(DELETES).toArray();
        steps.add(
                step(
                        "Delete 5,000 rows, in random order",
                        storage,
                        save,
                        () -> {
                            for (int i : order) rows.delete(2, addresses.get(i));
                        }));
        return steps;
    }

    private static List<Value> row(int i) {
        return List.of(new Value.Int(i), new Value.Text("customer " + i + " of a small shop"));
    }

    private static Step step(String name, Counting storage, Runnable save, Runnable work) {
        long reads = storage.reads;
        long writes = storage.writes;
        long start = System.nanoTime();
        work.run();
        save.run();
        double ms = (System.nanoTime() - start) / 1e6;
        return new Step(name, storage.reads - reads, storage.writes - writes, ms);
    }

    /** Replaces the times with the median of several runs. The counts are the same in each. */
    static List<Step> median(List<List<Step>> runs) {
        var out = new ArrayList<Step>();
        for (int i = 0; i < runs.getFirst().size(); i++) {
            int n = i;
            Step first = runs.getFirst().get(i);
            for (var run : runs) {
                Step other = run.get(i);
                if (other.reads() != first.reads() || other.writes() != first.writes()) {
                    throw new IllegalStateException("counts changed between runs: " + other);
                }
            }
            double[] ms = runs.stream().mapToDouble(run -> run.get(n).ms()).sorted().toArray();
            out.add(new Step(first.name(), first.reads(), first.writes(), ms[ms.length / 2]));
        }
        return out;
    }

    static void print(String title, int pages, List<Step> steps) {
        System.out.printf("%n%s, table of %,d pages%n", title, pages);
        for (Step s : steps) {
            System.out.printf(
                    "  %-42s reads %,9d  writes %,9d  %,8.1f ms%n",
                    s.name(), s.reads(), s.writes(), s.ms());
        }
    }

    /** Counts whole pages going to and from storage. Adding a page writes it once, empty. */
    static final class Counting implements Storage {
        private final Storage inner;
        long reads;
        long writes;

        Counting(Storage inner) {
            this.inner = inner;
        }

        @Override
        public int pageCount() {
            return inner.pageCount();
        }

        @Override
        public int allocate() {
            writes++;
            return inner.allocate();
        }

        @Override
        public void read(int pageId, byte[] target) {
            reads++;
            inner.read(pageId, target);
        }

        @Override
        public void write(int pageId, byte[] source) {
            writes++;
            inner.write(pageId, source);
        }

        @Override
        public void flush() {
            inner.flush();
        }

        @Override
        public void close() {
            inner.close();
        }
    }
}
