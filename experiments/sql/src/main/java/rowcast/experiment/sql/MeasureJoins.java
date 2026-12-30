package rowcast.experiment.sql;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.concurrent.TimeUnit;
import rowcast.disk.FileStorage;
import rowcast.query.Database;
import rowcast.query.JoinMethod;
import rowcast.query.Result;
import rowcast.storage.Storage;
import rowcast.trace.Trace;
import rowcast.trace.TraceEvent;

/**
 * Joins tables of several sizes in all three ways and measures time and page reads. The tables are
 * in a file, and the pool has 1,000 pages as in the shell. Every table t has a key k with an index.
 * Tables of up to 100,000 rows have the keys 0, 1, 2 and so on, each once and in no order. The
 * table with a million rows has random keys below 100,000.
 */
public final class MeasureJoins {
    private static final long SEED = 20261230;
    private static final int POOL = 1_000;
    private static final int[] SIZES = {1, 10, 100, 1_000, 10_000, 100_000, 1_000_000};
    private static final int KEYS = 100_000;
    private static final long WARM_UP = 1_000_000_000L; // At least a second, and two runs.
    private static final int RUNS = 7;
    private static final long SLOW = 2_000_000_000L; // From here on, fewer runs are enough.
    private static final int SLOW_RUNS = 3;
    private static final long TOO_MANY_PAIRS = 1_000_000_000L;

    private static final int[][] CASES = {
        {10, 10},
        {100, 100},
        {1_000, 10_000},
        {1, 100_000},
        {10, 1_000_000},
        {100_000, 100},
        {100_000, 100_000},
        {100_000, 1_000_000},
        {1_000_000, 100},
    };

    private MeasureJoins() {}

    /** Counts what the pool asks for. It may still come from the memory of the operating system. */
    private static final class Counting implements Storage {
        private final Storage file;
        long reads;

        Counting(Storage file) {
            this.file = file;
        }

        @Override
        public int pageCount() {
            return file.pageCount();
        }

        @Override
        public int allocate() {
            return file.allocate();
        }

        @Override
        public void read(int pageId, byte[] target) {
            reads++;
            file.read(pageId, target);
        }

        @Override
        public void write(int pageId, byte[] source) {
            file.write(pageId, source);
        }

        @Override
        public void flush() {
            file.flush();
        }

        @Override
        public void close() {
            file.close();
        }
    }

    public static void main(String[] args) throws Exception {
        Path file = Path.of(args[0]);
        if (args.length > 1) {
            limited(file, JoinMethod.valueOf(args[1]), args[2]);
            return;
        }
        fill(file);
        System.out.printf(
                "%-24s %-12s %10s %12s %12s %21s %s%n",
                "left x right",
                "join",
                "result",
                "reads, cold",
                "reads, warm",
                "ms, median (all runs)",
                "runs: warm-up, then timed");
        for (int[] sizes : CASES) {
            for (JoinMethod method : JoinMethod.values()) measure(file, sizes[0], sizes[1], method);
        }
        System.out.printf("%nWhat the hash table keeps in memory%n");
        for (int size : new int[] {10_000, 100_000, 1_000_000}) memory(file, size);
        System.out.printf("%n10 x 1,000,000 with little memory for Java%n");
        for (String heap : new String[] {"64m", "128m", "256m", "512m", "1g"}) {
            // The loop keeps nothing, so if it works with the least memory, it works with more.
            if (heap.equals("64m")) child(file, JoinMethod.NESTED_LOOP, heap);
            child(file, JoinMethod.HASH, heap);
            child(file, JoinMethod.INDEX, heap);
        }
    }

    // Tables

    private static void fill(Path file) throws IOException {
        Files.deleteIfExists(file);
        long start = System.nanoTime();
        try (var database = new Database(new FileStorage(file), 50_000, Trace.OFF)) {
            for (int size : SIZES) {
                var random = new Random(SEED + size);
                database.run("CREATE TABLE t" + size + " (id INT, k INT, v INT, note TEXT)");
                int[] keys = keys(size, random);
                for (int i = 0; i < size; i += 1_000) {
                    var sql = new StringBuilder("INSERT INTO t" + size + " VALUES ");
                    for (int j = i; j < Math.min(size, i + 1_000); j++) {
                        if (j > i) sql.append(", ");
                        sql.append("(" + j + ", " + keys[j] + ", " + random.nextInt(1_000));
                        sql.append(", 'a note of some length, number " + j + "')");
                    }
                    database.run(sql.toString());
                }
                database.run("CREATE INDEX k" + size + " ON t" + size + " (k)");
            }
        }
        System.out.printf(
                "%,d pages of 4 KB, filled in %.1f s; pool of %,d pages%n",
                Files.size(file) / Storage.PAGE_SIZE, (System.nanoTime() - start) / 1e9, POOL);
        var storage = new Counting(new FileStorage(file));
        try (var database = new Database(storage, 1, Trace.OFF)) {
            for (int size : SIZES) {
                long before = storage.reads;
                database.run("SELECT COUNT(*) FROM t" + size);
                System.out.printf(
                        "  t%d: %,d page reads for a scan%n", size, storage.reads - before);
            }
        }
        System.out.println();
    }

    private static int[] keys(int size, Random random) {
        if (size > KEYS) return random.ints(size, 0, KEYS).toArray();
        int[] keys = new int[size];
        for (int i = 0; i < size; i++) {
            int j = random.nextInt(i + 1);
            keys[i] = keys[j];
            keys[j] = i;
        }
        return keys;
    }

    // Time and reads

    private static String sql(int left, int right) {
        return "SELECT COUNT(*), SUM(r.v) FROM t" + left + " l JOIN t" + right + " r ON l.k = r.k";
    }

    private static void measure(Path file, int left, int right, JoinMethod method) {
        String name = String.format("%,d x %,d", left, right);
        if (method == JoinMethod.NESTED_LOOP && (long) left * right >= TOO_MANY_PAIRS) {
            System.out.printf(
                    "%-24s %-12s not run: %,d pairs%n", name, method.words, (long) left * right);
            return;
        }
        var storage = new Counting(new FileStorage(file));
        try (var database = new Database(storage, POOL, Trace.OFF)) {
            database.joinWith(method);
            String sql = sql(left, right);
            long before = storage.reads;
            long begin = System.nanoTime();
            var first = ((Result.Rows) database.run(sql)).rows();
            long cold = storage.reads - before;
            boolean slow = System.nanoTime() - begin > SLOW;
            int warm = 1;
            while (!slow && (warm < 2 || System.nanoTime() - begin < WARM_UP)) {
                database.run(sql);
                warm++;
            }
            int runs = slow ? SLOW_RUNS : RUNS;
            double[] times = new double[runs];
            before = storage.reads;
            for (int i = 0; i < runs; i++) {
                long start = System.nanoTime();
                var again = ((Result.Rows) database.run(sql)).rows();
                times[i] = (System.nanoTime() - start) / 1e6;
                if (!again.equals(first)) throw new IllegalStateException("another answer");
            }
            long reads = (storage.reads - before) / runs;
            Arrays.sort(times);
            System.out.printf(
                    "%-24s %-12s %10s %,12d %,12d %10.3f (%.3f to %.3f) %d, then %d%n",
                    name,
                    method.words,
                    ((rowcast.row.Value.Int) first.getFirst().getFirst()).value(),
                    cold,
                    reads,
                    times[runs / 2],
                    times[0],
                    times[runs - 1],
                    warm,
                    runs);
        }
    }

    // Memory

    private static long used() {
        for (int i = 0; i < 3; i++) System.gc();
        var runtime = Runtime.getRuntime();
        return runtime.totalMemory() - runtime.freeMemory();
    }

    /**
     * Looks at the moment when the table is complete and the first row on the left is looked up.
     */
    private static void memory(Path file, int right) {
        long[] used = new long[2];
        var trace =
                Trace.to(event -> {
                    if (event instanceof TraceEvent.HashSearched && used[1] == 0) used[1] = used();
                });
        try (var database = new Database(new FileStorage(file), POOL, trace)) {
            database.joinWith(JoinMethod.HASH);
            // Fills the pool, so that its pages are not counted.
            database.run("SELECT COUNT(*) FROM t1000000");
            used[0] = used();
            database.run(sql(1, right));
            long bytes = used[1] - used[0];
            System.out.printf(
                    "  %,9d rows: %,8.1f MB, %d bytes for each row%n",
                    right, bytes / 1e6, bytes / right);
        }
    }

    private static void child(Path file, JoinMethod method, String heap) throws Exception {
        var command =
                new ArrayList<>(List.of(ProcessHandle.current().info().command().orElseThrow()));
        command.addAll(List.of("-Xmx" + heap, "-cp", System.getProperty("java.class.path")));
        command.addAll(List.of(MeasureJoins.class.getName(), file.toString(), method.name(), heap));
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        boolean ended = process.waitFor(60, TimeUnit.SECONDS);
        if (!ended) process.destroyForcibly().waitFor();
        String text = new String(process.getInputStream().readAllBytes());
        String told = text.lines().filter(line -> line.startsWith("  ")).findFirst().orElse(null);
        System.out.println(
                told != null
                        ? told
                        : String.format(
                                "  %-5s %-12s %s",
                                heap, method.words, ended ? text : "stopped after 60 s"));
    }

    /** In a program of its own, started with less memory. */
    private static void limited(Path file, JoinMethod method, String heap) {
        String outcome;
        try (var database = new Database(new FileStorage(file), POOL, Trace.OFF)) {
            database.joinWith(method);
            long start = System.nanoTime();
            database.run(sql(10, 1_000_000));
            outcome =
                    String.format(
                            "worked, %.0f ms (one run, cold)", (System.nanoTime() - start) / 1e6);
        } catch (OutOfMemoryError e) {
            outcome = "OUT OF MEMORY";
        }
        System.out.printf("  %-5s %-12s %s%n", heap, method.words, outcome);
    }
}
