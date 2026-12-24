package rowcast.experiment.pool;

import java.util.Random;
import java.util.stream.IntStream;

/**
 * Page requests in the order an engine would make them, for a table of 1,000 pages with 50 rows in
 * each. A seed always gives the same requests.
 */
final class Workloads {
    static final int PAGES = 1_000;
    static final int ROWS_PER_PAGE = 50;
    static final int POPULAR_ROWS = 100;
    static final int LOOKUPS = 100_000;

    private Workloads() {}

    /**
     * @param pages the page wanted by each request
     * @param scan which of them were made by a table scan; the rest look up one row
     */
    record Requests(int[] pages, boolean[] scan) {}

    enum Kind {
        POPULAR("A few popular rows"),
        SCAN("Full table scan, 10 times"),
        BETWEEN("Mixed: 1,000 lookups, then a scan"),
        TOGETHER("Mixed: a lookup, then one scan page"),
        ROW_BY_ROW("Mixed: a lookup, then one scan row"),
        ROWS_BETWEEN("Mixed: 1,000 lookups, then a scan asking once per row"),
        CHANGING("Popular rows that keep changing");

        final String title;

        Kind(String title) {
            this.title = title;
        }
    }

    static Requests make(Kind kind, long seed) {
        var out = new Builder(new Random(seed));
        switch (kind) {
            case POPULAR -> out.lookups(LOOKUPS);
            case SCAN -> {
                for (int i = 0; i < 10; i++) out.scan();
            }
            case BETWEEN -> {
                for (int i = 0; i < LOOKUPS / 1_000; i++) {
                    out.lookups(1_000);
                    out.scan();
                }
            }
            case TOGETHER -> {
                for (int i = 0; i < LOOKUPS; i++) {
                    out.lookups(1);
                    out.add(i % PAGES, true);
                }
            }
            case ROW_BY_ROW -> {
                for (int i = 0; i < LOOKUPS; i++) {
                    out.lookups(1);
                    out.add(i / ROWS_PER_PAGE % PAGES, true);
                }
            }
            case ROWS_BETWEEN -> {
                for (int i = 0; i < 10; i++) {
                    out.lookups(1_000);
                    for (int row = 0; row < PAGES * ROWS_PER_PAGE; row++) {
                        out.add(row / ROWS_PER_PAGE, true);
                    }
                }
            }
            case CHANGING -> {
                for (int i = 0; i < LOOKUPS / 5_000; i++) {
                    out.choosePopularRows();
                    out.lookups(5_000);
                }
            }
        }
        return out.done();
    }

    private static final class Builder {
        private final Random random;
        private final IntStream.Builder pages = IntStream.builder();
        private final IntStream.Builder scan = IntStream.builder();
        private final int[] popular = new int[POPULAR_ROWS];

        Builder(Random random) {
            this.random = random;
            choosePopularRows();
        }

        void choosePopularRows() {
            for (int i = 0; i < popular.length; i++) popular[i] = anyRow();
        }

        private int anyRow() {
            return random.nextInt(PAGES * ROWS_PER_PAGE);
        }

        /** Nine lookups in ten want a popular row. The tenth wants any row. */
        void lookups(int count) {
            for (int i = 0; i < count; i++) {
                boolean wantsPopular = random.nextInt(10) > 0;
                int row = wantsPopular ? popular[random.nextInt(popular.length)] : anyRow();
                add(row / ROWS_PER_PAGE, false);
            }
        }

        void scan() {
            for (int page = 0; page < PAGES; page++) add(page, true);
        }

        void add(int page, boolean byScan) {
            pages.add(page);
            scan.add(byScan ? 1 : 0);
        }

        Requests done() {
            int[] flags = scan.build().toArray();
            var byScan = new boolean[flags.length];
            for (int i = 0; i < flags.length; i++) byScan[i] = flags[i] == 1;
            return new Requests(pages.build().toArray(), byScan);
        }
    }
}
