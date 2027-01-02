package rowcast.index;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import rowcast.disk.FileStorage;
import rowcast.row.RowAddress;
import rowcast.row.RowStore;
import rowcast.row.Value;
import rowcast.storage.BufferPool;
import rowcast.storage.MemoryStorage;
import rowcast.storage.PageSpace;
import rowcast.trace.Trace;
import rowcast.trace.TraceEvent;

class BPlusTreeTest {
    private static final long SEED = 20261226;

    @TempDir Path folder;

    private final BufferPool pool = new BufferPool(new MemoryStorage(), 1, Trace.OFF);
    private final PageSpace space = new PageSpace(pool, Trace.OFF);

    private static Value number(long value) {
        return new Value.Int(value);
    }

    private static RowAddress row(int number) {
        return new RowAddress(1 + number / 100, number % 100);
    }

    /** Checks the tree's rules, and that the file has no page that nobody uses. */
    private static TreeChecker.Report check(PageSpace space, BPlusTree tree, TreeModel model) {
        var report = TreeChecker.check(tree);
        assertEquals(model.size(), report.entries());
        space.checkEveryPageIsUsedOnce(report.pages());
        return report;
    }

    /** Counts what the tree did, to be sure that the random work reached every kind of change. */
    private static final class Counts {
        final Map<String, Integer> seen = new HashMap<>();
        private boolean borrowed;
        private int newPage;

        void add(TraceEvent event) {
            switch (event) {
                case TraceEvent.TreeSplit split -> {
                    newPage = split.right();
                    count(split.page() == split.tree() ? "root split" : "split");
                    if (borrowed) count("split because of a borrow");
                }
                case TraceEvent.TreeBorrow borrow -> {
                    count("borrow");
                    borrowed = true;
                }
                case TraceEvent.TreeMerge merge -> count("merge");
                case TraceEvent.TreeShrink shrink -> count("shrink");
                case TraceEvent.TreeNode node -> {
                    if (node.page() == newPage && node.level() == 0 && node.keys().size() == 1) {
                        count("split at the end");
                    }
                    newPage = 0;
                }
                default -> {}
            }
        }

        void nextOperation() {
            borrowed = false;
        }

        private void count(String what) {
            seen.merge(what, 1, Integer::sum);
        }

        void require(String... all) {
            for (String what : all) assertTrue(seen.containsKey(what), "never saw a " + what);
        }
    }

    /**
     * The main test: a million random inserts, deletes, lookups and range scans on a real file must
     * give the same answers as a sorted map. The pool holds 8 pages. The tree grows and shrinks
     * five times and the file is closed and opened again twenty times.
     */
    @Tag("slow") // So that breakTree can try the quick tests first.
    @Test
    void aMillionRandomOperationsMatchASortedMap() {
        var random = new Random(SEED);
        var model = new TreeModel();
        var counts = new Counts();
        var trace = Trace.to(counts::add);
        Path file = folder.resolve("tree.db");
        int root = 0;
        int most = 0;
        int highest = 0;

        for (int step = 0; step < 1_000_000; ) {
            try (var pool = new BufferPool(new FileStorage(file), 8, Trace.OFF)) {
                var space = new PageSpace(pool, Trace.OFF);
                var tree =
                        step == 0
                                ? BPlusTree.create(space, trace)
                                : new BPlusTree(space, root, trace);
                root = tree.root(); // Never changes: the next session opens the same page.
                do {
                    counts.nextOperation();
                    boolean growing = step / 100_000 % 2 == 0;
                    randomOperation(random, tree, model, growing ? 65 : 20, growing ? 80 : 90);
                    step++;
                    if (step % 2_000 == 0) {
                        var report = check(space, tree, model);
                        assertEquals(List.of(), pool.pinnedPages());
                        most = Math.max(most, model.size());
                        highest = Math.max(highest, report.height());
                    }
                } while (step % 50_000 != 0);
                assertEquals(
                        model.scan(KeyRange.all(), Integer.MAX_VALUE),
                        TreeModel.scan(tree, KeyRange.all(), Integer.MAX_VALUE));
            }
        }
        System.out.println(
                "1,000,000 operations, at most "
                        + most
                        + " entries, height "
                        + highest
                        + ", "
                        + counts.seen);
        counts.require("split", "split at the end", "root split", "borrow", "merge", "shrink");
        assertTrue(highest >= 3, "the tree never had a level between root and leaves");
    }

    /** Below the first number: insert. Below the second: delete. Otherwise: search. */
    private static void randomOperation(
            Random random, BPlusTree tree, TreeModel model, int insert, int delete) {
        int action = random.nextInt(100);
        if (action < insert) {
            // Sometimes a pair that is already there.
            var old = action == 0 && model.size() > 0 ? model.any(random) : null;
            // And sometimes a new highest key, as an id that grows with every row would be.
            Value fresh = action % 10 == 1 ? above(model.highest()) : TreeModel.randomKey(random);
            Value key = old != null ? old.key() : fresh;
            var row =
                    old != null
                            ? old.row()
                            : new RowAddress(random.nextInt(1, 1_000_000), random.nextInt(300));
            assertEquals(model.insert(key, row), tree.insert(key, row));
        } else if (action < delete && model.size() > 0) {
            var pair = action % 10 == 1 ? model.removeHighest() : model.removeAny(random);
            assertTrue(tree.delete(writtenDifferently(pair.key()), pair.row()));
            if (action % 8 == 0) assertFalse(tree.delete(pair.key(), pair.row()));
        } else if (action < 98) {
            boolean known = random.nextBoolean() && model.size() > 0;
            Value key = known ? model.any(random).key() : TreeModel.randomKey(random);
            assertEquals(model.find(key), tree.find(writtenDifferently(key)));
        } else {
            var range = randomRange(random);
            assertEquals(model.scan(range, 300), TreeModel.scan(tree, range, 300));
        }
    }

    /** Dates sort after all other kinds. */
    private static Value above(Value highest) {
        return new Value.Date(
                highest instanceof Value.Date(LocalDate day)
                        ? day.plusDays(1)
                        : LocalDate.ofEpochDay(0));
    }

    /** 1.5 becomes 1.50, which must be the same key. */
    private static Value writtenDifferently(Value key) {
        if (!(key instanceof Value.Decimal(BigDecimal number))) return key;
        return new Value.Decimal(number.setScale(number.scale() + 1));
    }

    private static KeyRange randomRange(Random random) {
        return new KeyRange(
                random.nextInt(8) == 0 ? null : TreeModel.randomKey(random),
                random.nextBoolean(),
                random.nextInt(8) == 0 ? null : TreeModel.randomKey(random),
                random.nextBoolean());
    }

    /**
     * With few keys per node, nearly every operation changes the shape of the tree, and it is many
     * levels high. All rules are checked after every single one, with one page of memory.
     */
    @ParameterizedTest
    @ValueSource(ints = {3, 4, 5, 6})
    void smallNodesFollowTheRulesAfterEveryStep(int maxKeys) {
        var random = new Random(SEED + maxKeys);
        var model = new TreeModel();
        var counts = new Counts();
        var tree = BPlusTree.create(space, maxKeys, Trace.to(counts::add));
        int highest = 0;
        for (int step = 0; step < 12_000; step++) {
            boolean growing = step / 1_500 % 2 == 0;
            randomOperation(random, tree, model, growing ? 60 : 20, growing ? 80 : 90);
            highest = Math.max(highest, check(space, tree, model).height());
            assertEquals(List.of(), pool.pinnedPages());
        }
        counts.require("split", "split at the end", "root split", "borrow", "merge", "shrink");
        assertTrue(highest >= 4, "height only reached " + highest);
    }

    // The last leaf: it may be nearly empty, so that keys in order leave full leaves behind

    /** All leaves from left to right, such as "[10 20 30] [40]". Checks the tree as well. */
    private static String leaves(BPlusTree tree) {
        TreeChecker.check(tree);
        Node node = tree.read(tree.root());
        while (node.level > 0) node = tree.read(node.link);
        var text = new StringBuilder();
        while (true) {
            var keys = new ArrayList<String>();
            for (byte[] entry : node.entries) keys.add(KeyFormat.describe(Entry.key(entry)));
            text.append("[").append(String.join(" ", keys)).append("]");
            if (node.next == 0) return text.toString();
            text.append(" ");
            node = tree.read(node.next);
        }
    }

    private BPlusTree threeKeysPerNode(int... keys) {
        var tree = BPlusTree.create(space, 3, Trace.OFF);
        for (int key : keys) tree.insert(number(key), row(key));
        return tree;
    }

    private static void delete(BPlusTree tree, int... keys) {
        for (int key : keys) assertTrue(tree.delete(number(key), row(key)));
    }

    @Test
    void keysInOrderLeaveFullLeaves() {
        assertEquals("[10 20 30] [40]", leaves(threeKeysPerNode(10, 20, 30, 40)));
        assertEquals(
                "[10 20 30] [40 50 60] [70 80 90] [100]",
                leaves(threeKeysPerNode(10, 20, 30, 40, 50, 60, 70, 80, 90, 100)));

        // With whole pages: 213 integers fit into a leaf.
        var tree = BPlusTree.create(space, Trace.OFF);
        for (int i = 0; i < 10 * 213 + 1; i++) tree.insert(number(i), row(i));
        var report = TreeChecker.check(tree);
        assertEquals(11, report.leaves());
        assertEquals(12, report.pages().size());
    }

    /** Rows with one key are ordered by address, so rows of a growing table are in order too. */
    @Test
    void equalKeysInOrderLeaveFullLeaves() {
        var tree = BPlusTree.create(space, 3, Trace.OFF);
        for (int i = 1; i <= 7; i++) tree.insert(number(5), row(i));
        assertEquals("[5 5 5] [5 5 5] [5]", leaves(tree));
    }

    @Test
    void onlyTheHighestKeyOfTheLastLeafStartsANewOne() {
        var tree = threeKeysPerNode(10, 20, 30, 40, 50, 60);
        assertEquals("[10 20 30] [40 50 60]", leaves(tree));
        tree.insert(number(35), row(35)); // Below 40, so it is the highest of the first leaf.
        assertEquals("[10 20] [30 35] [40 50 60]", leaves(tree));
        tree.insert(number(45), row(45)); // In the middle of the full last leaf.
        assertEquals("[10 20] [30 35] [40 45] [50 60]", leaves(tree));
        tree.insert(number(36), row(36));
        tree.insert(number(37), row(37)); // The highest of a full leaf again, but not the last.
        assertEquals("[10 20] [30 35] [36 37] [40 45] [50 60]", leaves(tree));
    }

    @Test
    void theLastLeafIsLeftAloneUntilItIsEmpty() {
        var tree = threeKeysPerNode(10, 20, 30, 40, 50, 60);
        delete(tree, 60, 50);
        assertEquals("[10 20 30] [40]", leaves(tree));
        int before = space.freePages().size();
        delete(tree, 40);
        assertEquals("[10 20 30]", leaves(tree)); // Now this one is the last.
        assertTrue(space.freePages().size() > before);
        tree.insert(number(40), row(40));
        assertEquals("[10 20 30] [40]", leaves(tree));

        // After deletes there is room, so the highest key does not start a new leaf.
        tree.insert(number(50), row(50));
        tree.insert(number(60), row(60));
        delete(tree, 50);
        tree.insert(number(70), row(70));
        assertEquals("[10 20 30] [40 60 70]", leaves(tree));
        tree.insert(number(80), row(80));
        assertEquals("[10 20 30] [40 60 70] [80]", leaves(tree));
    }

    @Test
    void aNeighbourThatIsTooEmptyUsesTheLastLeaf() {
        var tree = threeKeysPerNode(10, 20, 30, 40, 50, 60);
        delete(tree, 10, 20); // Four keys are left, too many for one leaf.
        assertEquals("[30 40] [50 60]", leaves(tree));
        delete(tree, 60, 40); // The last leaf has one key, and now its neighbour as well.
        assertEquals("[30 50]", leaves(tree));
    }

    /** Down to nothing from the right and up again, for every size of node. */
    @ParameterizedTest
    @ValueSource(ints = {0, 3, 4, 5, 6})
    void theRightEdgeFollowsTheRulesAfterEveryStep(int maxKeys) {
        var random = new Random(SEED + maxKeys);
        var model = new TreeModel();
        var counts = new Counts();
        var trace = Trace.to(counts::add);
        var tree =
                maxKeys == 0
                        ? BPlusTree.create(space, trace)
                        : BPlusTree.create(space, maxKeys, trace);
        long highest = 1_000_000;
        for (int step = 0; step < 6_000; step++) {
            boolean growing = step / 1_000 % 2 == 0;
            int action = random.nextInt(100);
            if (model.size() == 0 || action < (growing ? 70 : 15)) {
                highest += random.nextInt(1, 20);
                insert(tree, model, highest, random, step);
            } else if (action < 85) {
                var pair = model.removeHighest();
                assertTrue(tree.delete(pair.key(), pair.row()));
            } else if (action < 95) {
                // A little below the highest: late, as from a slower transaction.
                insert(tree, model, highest - random.nextInt(100), random, step);
            } else {
                var pair = model.removeAny(random);
                assertTrue(tree.delete(pair.key(), pair.row()));
            }
            check(space, tree, model);
        }
        assertEquals(model.scan(KeyRange.all(), 9_999), scan(tree, KeyRange.all()));
        counts.require("split", "split at the end", "root split", "borrow", "merge", "shrink");
        while (model.size() > 0) {
            var pair = model.removeHighest();
            assertTrue(tree.delete(pair.key(), pair.row()));
            check(space, tree, model);
        }
        assertEquals(List.of(tree.root()), TreeChecker.check(tree).pages());
    }

    /** Text of very different lengths, so that a leaf counted in bytes is full at any size. */
    private static void insert(
            BPlusTree tree, TreeModel model, long number, Random random, int step) {
        var key = new Value.Text(number + "x".repeat(random.nextInt(4) * 200));
        assertEquals(model.insert(key, row(step)), tree.insert(key, row(step)));
    }

    /** A checker that is too kind would hide every mistake in the tree. */
    @Test
    void theCheckerAllowsANearlyEmptyLeafOnlyAtTheEnd() {
        var tree = BPlusTree.create(space, Trace.OFF);
        for (int i = 0; i < 3 * 213; i++) tree.insert(number(i), row(i));
        Node root = tree.read(tree.root());
        assertEquals(2, root.entries.size());

        keepFirst(tree, root.child(2), 1);
        TreeChecker.check(tree);
        keepFirst(tree, root.child(2), 0);
        assertThrows(IllegalStateException.class, () -> TreeChecker.check(tree));

        var other = BPlusTree.create(space, Trace.OFF);
        for (int i = 0; i < 3 * 213; i++) other.insert(number(i), row(i));
        keepFirst(other, other.read(other.root()).child(1), 60);
        assertThrows(IllegalStateException.class, () -> TreeChecker.check(other));
    }

    /** Empties a leaf without telling the tree. */
    private static void keepFirst(BPlusTree tree, int leaf, int entries) {
        try (var pinned = tree.pin(leaf)) {
            var page = pinned.page();
            while (page.slotCount() > entries) page.removeAt(page.slotCount() - 1);
            pinned.markDirty();
        }
    }

    @Test
    void deletingEverythingGivesAllPagesBack() {
        for (boolean fromTheLeft : new boolean[] {true, false}) {
            var tree = BPlusTree.create(space, Trace.OFF);
            for (int i = 0; i < 5_000; i++) tree.insert(number(i), row(i));
            assertTrue(TreeChecker.check(tree).pages().size() > 20);
            for (int i = 0; i < 5_000; i++) {
                int key = fromTheLeft ? i : 4_999 - i;
                assertTrue(tree.delete(number(key), row(key)));
            }
            assertEquals(List.of(tree.root()), TreeChecker.check(tree).pages());
            space.free(tree.root());
        }
        space.checkEveryPageIsUsedOnce(List.of());
        assertTrue(pool.pageCount() < 60, "the second tree did not reuse the first one's pages");
    }

    /** More rows with one key than fit in a leaf, between two other keys. */
    @Test
    void manyRowsCanHaveTheSameKey() {
        var tree = BPlusTree.create(space, Trace.OFF);
        var chennai = new Value.Text("Chennai");
        var expected = new ArrayList<RowAddress>();
        for (int i = 0; i < 3_000; i++) {
            int shuffled = i * 7 % 3_000;
            assertTrue(tree.insert(chennai, row(shuffled)));
            expected.add(row(i));
        }
        tree.insert(new Value.Text("Bengaluru"), row(1));
        tree.insert(new Value.Text("Coimbatore"), row(1));
        assertFalse(tree.insert(chennai, row(5)));
        assertTrue(TreeChecker.check(tree).leaves() > 10);
        assertEquals(expected, tree.find(chennai));

        assertTrue(tree.delete(chennai, row(1_234)));
        assertFalse(tree.delete(chennai, row(1_234)));
        expected.remove(1_234);
        assertEquals(expected, tree.find(chennai));
        assertEquals(List.of(row(1)), tree.find(new Value.Text("Coimbatore")));
    }

    @Test
    void rangesStartAndEndWhereTheyShould() {
        var tree = BPlusTree.create(space, 3, Trace.OFF);
        tree.insert(Value.NULL, row(99));
        for (int i = 10; i <= 50; i += 10) {
            tree.insert(number(i), row(i));
            tree.insert(number(i), row(i + 1));
        }
        assertEquals(rows(20, 21, 30, 31), scan(tree, KeyRange.between(number(20), number(30))));
        assertEquals(rows(20, 21), scan(tree, new KeyRange(number(20), true, number(30), false)));
        assertEquals(rows(30, 31), scan(tree, new KeyRange(number(20), false, number(30), true)));
        assertEquals(rows(20, 21), scan(tree, KeyRange.between(number(11), number(29))));
        assertEquals(rows(50, 51), scan(tree, new KeyRange(number(40), false, null, false)));
        assertEquals(rows(10, 11), scan(tree, new KeyRange(Value.NULL, false, number(20), false)));
        assertEquals(rows(99, 10, 11), scan(tree, new KeyRange(null, false, number(10), true)));
        assertEquals(11, scan(tree, KeyRange.all()).size());
        assertEquals(rows(), scan(tree, KeyRange.between(number(31), number(39))));
        assertEquals(rows(), scan(tree, KeyRange.between(number(30), number(20))));
        assertEquals(rows(), scan(tree, new KeyRange(number(50), false, null, false)));
    }

    private static List<RowAddress> rows(int... numbers) {
        return Arrays.stream(numbers).mapToObj(BPlusTreeTest::row).toList();
    }

    private static List<RowAddress> scan(BPlusTree tree, KeyRange range) {
        return TreeModel.scan(tree, range, Integer.MAX_VALUE);
    }

    /** As in DELETE ... WHERE id &gt; 100: the rows found by a scan leave the tree during it. */
    @Test
    void theTreeMayChangeDuringAScan() {
        var tree = BPlusTree.create(space, 3, Trace.OFF);
        for (int i = 0; i < 500; i++) tree.insert(number(i), row(i));
        var cursor = tree.scan(new KeyRange(number(100), false, null, false));
        for (int i = 101; i < 500; i++) {
            assertTrue(cursor.next());
            assertEquals(row(i), cursor.row());
            assertTrue(tree.delete(number(i), row(i)));
            // Behind the cursor, so it must not turn up.
            tree.insert(number(50), row(1_000 + i));
        }
        assertFalse(cursor.next());
        tree.insert(number(600), row(600)); // Ahead of it, so it must.
        assertTrue(cursor.next());
        assertEquals(row(600), cursor.row());
        assertFalse(cursor.next());
        TreeChecker.check(tree);
    }

    @Test
    void anEmptyTreeFindsNothing() {
        var tree = BPlusTree.create(space, Trace.OFF);
        assertEquals(List.of(), tree.find(number(1)));
        assertEquals(List.of(), scan(tree, KeyRange.all()));
        assertFalse(tree.delete(number(1), row(1)));
        assertThrows(IllegalStateException.class, () -> tree.scan(KeyRange.all()).row());
        assertEquals(1, TreeChecker.check(tree).height());
    }

    /** The case the length limit is for: six to a node, and every separator is long as well. */
    @Test
    void theLongestKeysWork() {
        var random = new Random(SEED);
        var model = new TreeModel();
        var counts = new Counts();
        var tree = BPlusTree.create(space, Trace.to(counts::add));
        for (int i = 0; i < 6_000; i++) {
            counts.nextOperation();
            if (random.nextInt(10) < (i < 3_000 ? 8 : 2) || model.size() == 0) {
                // A short or a longest key, so that nodes hold a few large or many small ones.
                int fill = random.nextBoolean() ? 643 : 0;
                Value key = new Value.Text(1_000 + random.nextInt(9_000) + "-" + "x".repeat(fill));
                assertEquals(model.insert(key, row(i)), tree.insert(key, row(i)));
            } else {
                var pair = model.removeAny(random);
                assertTrue(tree.delete(pair.key(), pair.row()));
            }
            if (i % 10 == 0) check(space, tree, model);
        }
        assertEquals(model.scan(KeyRange.all(), 9_999), scan(tree, KeyRange.all()));
        // Borrowing can put a longer key into the parent, which may then have no room for it.
        counts.require("split because of a borrow");
    }

    @Test
    void aRefusedKeyChangesNothing() {
        var tree = BPlusTree.create(space, Trace.OFF);
        tree.insert(number(1), row(1));
        var tooLong = new Value.Text("x".repeat(650));
        assertThrows(KeyTooLongException.class, () -> tree.insert(tooLong, row(2)));
        assertThrows(KeyTooLongException.class, () -> tree.find(tooLong));
        assertThrows(
                IllegalArgumentException.class, () -> tree.insert(number(2), new RowAddress(0, 1)));
        assertEquals(1, TreeChecker.check(tree).entries());
        assertEquals(List.of(), pool.pinnedPages());
    }

    /** Tables and trees grow in turn in one file. Each index must lead to its own table's rows. */
    @Test
    void tablesAndIndexesShareAFile() {
        var random = new Random(SEED);
        var tables = List.of(RowStore.create(space, Trace.OFF), RowStore.create(space, Trace.OFF));
        var trees = List.of(BPlusTree.create(space, Trace.OFF), BPlusTree.create(space, Trace.OFF));
        for (int i = 0; i < 4_000; i++) {
            int which = random.nextInt(2);
            var address = tables.get(which).insert(1, List.of(number(i), number(which)));
            trees.get(which).insert(number(i), address);
        }
        var inUse = new ArrayList<Integer>();
        for (int which = 0; which < 2; which++) {
            var cursor = trees.get(which).scan(KeyRange.all());
            long before = -1;
            while (cursor.next()) {
                var values = tables.get(which).read(cursor.row()).values();
                assertEquals(number(which), values.get(1));
                long id = ((Value.Int) values.get(0)).value();
                assertTrue(id > before);
                before = id;
            }
            inUse.addAll(tables.get(which).pages());
            inUse.addAll(TreeChecker.check(trees.get(which)).pages());
        }
        space.checkEveryPageIsUsedOnce(inUse);
        // A tree cannot be opened as a table, or as another tree.
        int tree = trees.get(0).root();
        int table = tables.get(0).firstPage();
        assertThrows(IllegalStateException.class, () -> new RowStore(space, tree, Trace.OFF));
        assertThrows(IllegalStateException.class, () -> new BPlusTree(space, table, Trace.OFF));
    }

    /** The website draws the tree from events alone, so they must be enough to follow it. */
    @Test
    void theTraceIsEnoughToDrawTheTree() {
        var random = new Random(SEED);
        var drawn = new HashMap<Integer, TraceEvent.TreeNode>();
        var trace = Trace.to(event -> follow(event, drawn));
        var traced = new PageSpace(new BufferPool(new MemoryStorage(), 4, Trace.OFF), trace);
        var tree = BPlusTree.create(traced, 3, trace);
        drawn.put(
                tree.root(),
                new TraceEvent.TreeNode(tree.root(), tree.root(), 0, List.of(), List.of(), 0));
        var model = new TreeModel();
        for (int step = 0; step < 3_000; step++) {
            boolean growing = step / 500 % 2 == 0;
            randomOperation(random, tree, model, growing ? 60 : 20, growing ? 80 : 90);
            var pages = TreeChecker.check(tree).pages();
            assertEquals(Set.copyOf(pages), drawn.keySet());
            for (int page : pages) {
                Node node = tree.read(page);
                var keys = new ArrayList<String>();
                var children = new ArrayList<Integer>();
                for (int i = 0; i < node.entries.size(); i++) {
                    byte[] entry = node.level == 0 ? node.entries.get(i) : node.separator(i);
                    keys.add(KeyFormat.describe(Entry.key(entry)));
                }
                for (int i = 0; node.level > 0 && i <= keys.size(); i++) {
                    children.add(node.child(i));
                }
                assertEquals(
                        new TraceEvent.TreeNode(
                                tree.root(), page, node.level, keys, children, node.next),
                        drawn.get(page));
            }
            // And a tree that nobody listened to can be told from its pages alone.
            var told = new HashMap<Integer, TraceEvent.TreeNode>();
            for (var node : tree.nodes()) assertNull(told.put(node.page(), node));
            assertEquals(drawn, told);
            assertEquals(tree.root(), tree.nodes().getFirst().page());
        }
    }

    private static void follow(TraceEvent event, Map<Integer, TraceEvent.TreeNode> drawn) {
        switch (event) {
            case TraceEvent.TreeNode node -> drawn.put(node.page(), node);
            case TraceEvent.PageFreed freed -> drawn.remove(freed.page());
            case TraceEvent.TreeInsert insert ->
                    drawn.compute(
                            insert.page(),
                            (page, leaf) -> {
                                var keys = new ArrayList<>(leaf.keys());
                                keys.add(insert.position(), insert.key());
                                return new TraceEvent.TreeNode(
                                        leaf.tree(), page, 0, keys, List.of(), leaf.next());
                            });
            case TraceEvent.TreeDelete delete ->
                    drawn.compute(
                            delete.page(),
                            (page, leaf) -> {
                                var keys = new ArrayList<>(leaf.keys());
                                assertEquals(delete.key(), keys.remove(delete.position()));
                                return new TraceEvent.TreeNode(
                                        leaf.tree(), page, 0, keys, List.of(), leaf.next());
                            });
            default -> {}
        }
    }

    /** Also when the key is the first or last in its leaf, and when it is not there. */
    @Test
    void aLookupVisitsOneNodePerLevel() {
        var events = new ArrayList<TraceEvent>();
        var tree = BPlusTree.create(space, 3, Trace.to(events::add));
        for (int i = 0; i < 200; i += 2) tree.insert(number(i), row(i));
        int height = TreeChecker.check(tree).height();
        for (int key = -1; key < 202; key++) {
            events.clear();
            assertEquals(key % 2 == 0 && key < 200 ? 1 : 0, tree.find(number(key)).size());
            assertEquals(height, events.size(), "key " + key);
            for (int i = 0; i < height; i++) {
                var visit = (TraceEvent.TreeVisit) events.get(i);
                assertEquals(height - 1 - i, visit.level());
            }
        }
    }
}
