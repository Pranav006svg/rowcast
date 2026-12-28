package rowcast.experiment;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import rowcast.index.BPlusTree;
import rowcast.index.KeyRange;
import rowcast.index.TreeChecker;
import rowcast.row.RowAddress;
import rowcast.row.Value;
import rowcast.storage.BufferPool;
import rowcast.storage.MemoryStorage;
import rowcast.storage.PageSpace;
import rowcast.trace.Trace;
import rowcast.trace.TraceEvent;

/** Runs the real B+ tree on both platforms: same answers, same pages, same trace. */
final class TreeCheck {
    private static final int KEYS = 20_000;

    private TreeCheck() {}

    static List<String> results() {
        var out = new ArrayList<String>();
        large(out);
        small(out);
        inOrder(out);
        return out;
    }

    /** Keys of every kind, inserted in a mixed order, then two thirds of them deleted. */
    private static void large(List<String> out) {
        var storage = new MemoryStorage();
        var pool = new BufferPool(storage, 8, Trace.OFF);
        var space = new PageSpace(pool, Trace.OFF);
        var tree = BPlusTree.create(space, Trace.OFF);
        for (int i = 0; i < KEYS; i++) tree.insert(key(i), row(i));
        out.add("tree full: " + shape(space, tree));
        int found = 0;
        for (int i = 0; i < KEYS; i++) if (tree.find(key(i)).contains(row(i))) found++;
        out.add("tree found " + found + " of " + KEYS);
        for (int i = 0; i < KEYS; i++) if (i % 3 > 0) tree.delete(key(i), row(i));
        out.add("tree after deleting: " + shape(space, tree));
        out.add("tree order " + order(tree));
        pool.flush();
        out.add("tree bytes " + EngineCheck.checksum(storage));
        try {
            tree.insert(new Value.Text("x".repeat(1_000)), row(1));
            out.add("tree missed a long key");
        } catch (RuntimeException e) {
            out.add("tree: " + e.getMessage());
        }
    }

    private static Value key(int i) {
        int mixed = (int) (i * 7_919L % KEYS);
        return switch (i % 6) {
            case 0 -> new Value.Int(mixed - KEYS / 2);
            case 1 -> new Value.Decimal(BigDecimal.valueOf(mixed - KEYS / 2, i % 4));
            case 2 -> new Value.Text("é சென்னை 🚆 " + mixed);
            case 3 -> new Value.Date(LocalDate.ofEpochDay(mixed - KEYS / 2));
            case 4 -> new Value.Text("a".repeat(mixed % 600));
            default -> i % 4 == 1 ? Value.NULL : new Value.Bool(i % 4 == 3);
        };
    }

    private static RowAddress row(int i) {
        return new RowAddress(1 + i / 100, i % 100);
    }

    private static String shape(PageSpace space, BPlusTree tree) {
        var report = TreeChecker.check(tree);
        space.checkEveryPageIsUsedOnce(report.pages());
        return report.entries()
                + " entries, height "
                + report.height()
                + ", leaves "
                + report.leaves()
                + ", free pages "
                + space.freePages().size();
    }

    private static int order(BPlusTree tree) {
        int hash = 17;
        var cursor = tree.scan(KeyRange.all());
        while (cursor.next()) {
            hash = 31 * (31 * hash + cursor.row().page()) + cursor.row().slot();
        }
        return hash;
    }

    /** A tree small enough to draw, as the website will use it. Compares every event. */
    private static void small(List<String> out) {
        var count = new int[7];
        var last = new String[1];
        var hash = new int[] {17};
        var trace =
                Trace.to(event -> {
                    last[0] = event.toString();
                    hash[0] = 31 * hash[0] + last[0].hashCode();
                    count[kind(event)]++;
                });
        var space = new PageSpace(new BufferPool(new MemoryStorage(), 1, Trace.OFF), Trace.OFF);
        var tree = BPlusTree.create(space, 3, trace);
        for (int i = 0; i < 500; i++) tree.insert(new Value.Int(i * 211 % 500), row(i));
        out.add("small tree: " + shape(space, tree));
        for (int i = 0; i < 480; i++) tree.delete(new Value.Int(i * 211 % 500), row(i));
        out.add("small tree: " + shape(space, tree));
        out.add("small tree split, borrow, merge, shrink, visit, node " + Arrays.toString(count));
        out.add("small tree events " + hash[0] + ", last " + last[0]);
    }

    /** Keys that only grow leave full leaves. Then the last leaf is emptied again and again. */
    private static void inOrder(List<String> out) {
        var space = new PageSpace(new BufferPool(new MemoryStorage(), 4, Trace.OFF), Trace.OFF);
        var tree = BPlusTree.create(space, Trace.OFF);
        for (int i = 0; i < KEYS; i++) tree.insert(new Value.Int(i), row(i));
        out.add("tree in order: " + shape(space, tree));
        for (int i = KEYS - 1; i >= KEYS / 2; i--) tree.delete(new Value.Int(i), row(i));
        out.add("tree without its upper half: " + shape(space, tree) + ", order " + order(tree));
    }

    private static int kind(TraceEvent event) {
        return switch (event) {
            case TraceEvent.TreeSplit split -> 0;
            case TraceEvent.TreeBorrow borrow -> 1;
            case TraceEvent.TreeMerge merge -> 2;
            case TraceEvent.TreeShrink shrink -> 3;
            case TraceEvent.TreeVisit visit -> 4;
            case TraceEvent.TreeNode node -> 5;
            default -> 6;
        };
    }
}
