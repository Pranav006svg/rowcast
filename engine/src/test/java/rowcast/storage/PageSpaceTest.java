package rowcast.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import rowcast.row.RowAddress;
import rowcast.row.RowStore;
import rowcast.row.Value;
import rowcast.trace.Trace;
import rowcast.trace.TraceEvent;

class PageSpaceTest {
    private final MemoryStorage storage = new MemoryStorage();
    private final BufferPool pool = new BufferPool(storage, 1, Trace.OFF);
    private final PageSpace space = new PageSpace(pool, Trace.OFF);

    private static String messageOf(Runnable action) {
        return assertThrows(IllegalStateException.class, action::run).getMessage();
    }

    @Test
    void aFreedPageIsUsedAgainBeforeTheFileGrows() {
        int tree = space.take(PageType.TREE, 0);
        int second = space.take(PageType.TREE, tree);
        int third = space.take(PageType.TREE, tree);
        space.free(second);
        space.free(third);
        assertEquals(List.of(third, second), space.freePages());
        assertEquals(third, space.take(PageType.ROWS, 0));
        assertEquals(second, space.take(PageType.ROWS, third));
        assertEquals(4, pool.pageCount());
        assertEquals(4, space.take(PageType.ROWS, third));
        space.checkEveryPageIsUsedOnce(List.of(tree, second, third, 4));
    }

    @Test
    void theFreeListSurvivesReopening() {
        int tree = space.take(PageType.TREE, 0);
        int other = space.take(PageType.TREE, tree);
        space.free(other);
        pool.flush();
        var reopened = new PageSpace(new BufferPool(storage, 1, Trace.OFF), Trace.OFF);
        assertEquals(List.of(other), reopened.freePages());
        assertEquals(other, reopened.take(PageType.ROWS, 0));
    }

    @Test
    void aPageIsOnlyGivenToItsOwner() {
        int table = space.take(PageType.ROWS, 0);
        int tree = space.take(PageType.TREE, 0);
        space.pin(table, PageType.ROWS, table).close();
        assertEquals(
                "expected page 2 to be ROWS owned by 1, it is TREE owned by 2",
                messageOf(() -> space.pin(tree, PageType.ROWS, table)));
        messageOf(() -> space.pin(table, PageType.ROWS, tree));
        messageOf(() -> space.pin(0, PageType.ROWS, table));
        messageOf(() -> new RowStore(space, tree, Trace.OFF));
        assertEquals(List.of(), pool.pinnedPages());
    }

    @Test
    void everyPageInUseHasAnOwner() {
        int table = space.take(PageType.ROWS, 0);
        int tree = space.take(PageType.TREE, 0);
        int second = space.take(PageType.ROWS, table);
        int freed = space.take(PageType.TREE, tree);
        space.free(freed);
        assertEquals(Map.of(table, table, tree, tree, second, table), space.owners());
        assertEquals(List.of(), pool.pinnedPages());
    }

    @Test
    void aPageCannotBeFreedTwice() {
        int table = space.take(PageType.ROWS, 0);
        space.free(table);
        assertEquals("page 1 is FREE, not in use", messageOf(() -> space.free(table)));
        messageOf(() -> space.free(0));
        assertEquals(List.of(table), space.freePages());
    }

    @Test
    void lostAndSharedPagesAreNamed() {
        int table = space.take(PageType.ROWS, 0);
        space.checkEveryPageIsUsedOnce(List.of(table));
        assertEquals(
                "page 1 has leaked", messageOf(() -> space.checkEveryPageIsUsedOnce(List.of())));
        assertEquals(
                "page 1 is used 2 times",
                messageOf(() -> space.checkEveryPageIsUsedOnce(List.of(table, table))));
    }

    @Test
    void anotherKindOfFileIsRefused() {
        var other = new MemoryStorage();
        var otherPool = new BufferPool(other, 1, Trace.OFF);
        otherPool.allocate().close();
        assertTrue(messageOf(() -> new PageSpace(otherPool, Trace.OFF)).startsWith("this file"));
        assertEquals(List.of(), otherPool.pinnedPages());
    }

    @Test
    void takingAndFreeingAreTraced() {
        var events = new ArrayList<TraceEvent>();
        var trace = Trace.to(events::add);
        var traced = new PageSpace(new BufferPool(new MemoryStorage(), 1, Trace.OFF), trace);
        traced.take(PageType.TREE, 0);
        traced.free(1);
        traced.take(PageType.ROWS, 0);
        assertEquals(
                List.of(
                        new TraceEvent.PageTaken(1, 1, false),
                        new TraceEvent.PageFreed(1),
                        new TraceEvent.PageTaken(1, 1, true)),
                events);
    }

    /** Two tables fill the same file in turn, and other pages come and go between theirs. */
    @Test
    void twoTablesInOneFileNeverSeeEachOther() {
        var random = new Random(20261226);
        List<RowStore> tables =
                List.of(RowStore.create(space, Trace.OFF), RowStore.create(space, Trace.OFF));
        var expected = List.of(new ArrayList<List<Value>>(), new ArrayList<List<Value>>());
        var others = new ArrayList<Integer>();
        for (int i = 0; i < 3_000; i++) {
            int which = random.nextInt(2);
            var row = List.<Value>of(new Value.Int(i), new Value.Text("table " + which));
            tables.get(which).insert(1, row);
            expected.get(which).add(row);
            if (i % 20 == 0) others.add(space.take(PageType.TREE, 0));
            if (i % 50 == 0) space.free(others.remove(random.nextInt(others.size())));
        }
        var inUse = new ArrayList<>(others);
        for (int which = 0; which < 2; which++) {
            var found = new TreeMap<Long, List<Value>>();
            tables.get(which)
                    .forEach((RowAddress at, rowcast.row.Row row) -> {
                        if (row.values().getFirst() instanceof Value.Int(long id)) {
                            found.put(id, row.values());
                        }
                    });
            assertEquals(expected.get(which), List.copyOf(found.values()));
            assertTrue(tables.get(which).pages().size() > 10);
            inUse.addAll(tables.get(which).pages());
        }
        space.checkEveryPageIsUsedOnce(inUse);
    }
}
