package rowcast.storage;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import org.junit.jupiter.api.Test;
import rowcast.trace.Trace;
import rowcast.trace.TraceEvent;
import rowcast.trace.TraceEvent.PageRead;
import rowcast.trace.TraceEvent.PageWrite;
import rowcast.trace.TraceEvent.PoolEvict;
import rowcast.trace.TraceEvent.PoolHit;
import rowcast.trace.TraceEvent.PoolMiss;
import rowcast.trace.TraceEvent.PoolNew;
import rowcast.trace.TraceEvent.PoolWriteBack;
import rowcast.trace.TraceEvent.PoolWriteBack.Reason;

class BufferPoolTest {
    private final FlakyStorage storage = new FlakyStorage();
    private final List<TraceEvent> events = new ArrayList<>();

    /** A pool whose storage already holds this many pages, with an empty trace. */
    private BufferPool pool(int frames, int pages) {
        var pager = new Pager(storage, Trace.OFF);
        for (int i = 0; i < pages; i++) pager.allocate(new Page());
        return new BufferPool(storage, frames, Trace.to(events::add));
    }

    private static void visit(BufferPool pool, int... pages) {
        for (int id : pages) pool.pin(id).close();
    }

    private static void change(BufferPool pool, int id) {
        try (var pinned = pool.pin(id)) {
            pinned.page().insert(new byte[] {1});
            pinned.markDirty();
        }
    }

    private int rowsStoredIn(int id) {
        var page = new Page();
        new Pager(storage, Trace.OFF).read(id, page);
        return page.slotCount();
    }

    @Test
    void aPageIsReadOnceWhileItStaysInThePool() {
        try (var pool = pool(2, 2)) {
            visit(pool, 0, 0, 1, 0);
            assertEquals(
                    List.of(
                            new PoolMiss(0, 0),
                            new PageRead(0),
                            new PoolHit(0, 0),
                            new PoolMiss(1, 1),
                            new PageRead(1),
                            new PoolHit(0, 0)),
                    events);
        }
    }

    @Test
    void aChangedPageIsWrittenBeforeItLeaves() {
        try (var pool = pool(1, 2)) {
            change(pool, 0);
            assertEquals(0, rowsStoredIn(0)); // Still only in memory.
            events.clear();
            visit(pool, 1);
            assertEquals(1, rowsStoredIn(0));
            assertEquals(
                    List.of(
                            new PoolMiss(1, 0),
                            new PoolWriteBack(0, 0, Reason.EVICTION),
                            new PageWrite(0),
                            new PoolEvict(0, 0),
                            new PageRead(1)),
                    events);
        }
    }

    @Test
    void anUnchangedPageIsNotWritten() {
        try (var pool = pool(1, 3)) {
            visit(pool, 0, 1, 2);
            pool.flush();
        }
        assertTrue(events.stream().noneMatch(PageWrite.class::isInstance), events.toString());
    }

    @Test
    void flushingWritesEachChangedPageOnceInPageOrder() {
        try (var pool = pool(3, 3)) {
            change(pool, 2);
            change(pool, 0);
            change(pool, 0);
            events.clear();
            pool.flush();
            pool.flush();
            assertEquals(
                    List.of(
                            new PoolWriteBack(0, 1, Reason.FLUSH),
                            new PageWrite(0),
                            new PoolWriteBack(2, 0, Reason.FLUSH),
                            new PageWrite(2)),
                    events);
        }
    }

    @Test
    void closingWritesChangedPagesAndClosesTheStorage() {
        var pool = pool(2, 1);
        change(pool, 0);
        events.clear();
        pool.close();
        pool.close();
        assertEquals(List.of(new PoolWriteBack(0, 0, Reason.CLOSE), new PageWrite(0)), events);
        assertTrue(storage.closed);
        assertThrows(IllegalStateException.class, () -> pool.pin(0));
        assertThrows(IllegalStateException.class, pool::allocate);
        assertThrows(IllegalStateException.class, pool::flush);
    }

    @Test
    void aNewPageIsInThePoolAtOnce() {
        try (var pool = pool(1, 0)) {
            try (var pinned = pool.allocate()) {
                assertEquals(0, pinned.page().number());
            }
            visit(pool, 0);
            assertEquals(List.of(new PoolNew(0, 0), new PageWrite(0), new PoolHit(0, 0)), events);
        }
    }

    @Test
    void whenEveryPageIsPinnedTheErrorSaysSo() {
        try (var pool = pool(2, 3)) {
            try (var a = pool.pin(0);
                    var b = pool.pin(1)) {
                var error = assertThrows(IllegalStateException.class, () -> pool.pin(2));
                assertEquals(
                        "all 2 pages in the buffer pool are in use (pages [0, 1]), so page 2 has"
                                + " nowhere to go; release one or use a larger pool",
                        error.getMessage());
                assertThrows(IllegalStateException.class, pool::allocate);
                assertEquals(3, pool.pageCount()); // The file did not grow for nothing.
                assertDoesNotThrow(() -> visit(pool, 0, 1)); // Pages already here still work.
            }
            visit(pool, 2);
        }
    }

    @Test
    void aPinnedPageNeverLeaves() {
        try (var pool = pool(3, 20)) {
            try (var pinned = pool.pin(7)) {
                pinned.page().insert(new byte[] {42});
                pinned.markDirty();
                for (int id = 0; id < 20; id++) visit(pool, id);
                assertEquals(42, pinned.page().row(0).get(0));
                assertEquals(7, pinned.page().number());
            }
        }
        assertTrue(events.stream().anyMatch(PoolEvict.class::isInstance));
        assertTrue(
                events.stream().noneMatch(e -> e instanceof PoolEvict evict && evict.page() == 7));
    }

    @Test
    void aPagePinnedTwiceNeedsTwoReleases() {
        try (var pool = pool(1, 2)) {
            var first = pool.pin(0);
            var second = pool.pin(0);
            first.close();
            first.close(); // Closing one handle twice must not use up the other's pin.
            assertEquals(List.of(0), pool.pinnedPages());
            assertThrows(IllegalStateException.class, () -> pool.pin(1));
            second.close();
            assertEquals(List.of(), pool.pinnedPages());
            visit(pool, 1);
        }
    }

    @Test
    void aReleasedPageCannotBeUsedByMistake() {
        try (var pool = pool(1, 1)) {
            var pinned = pool.pin(0);
            pinned.close();
            var error = assertThrows(IllegalStateException.class, pinned::page);
            assertEquals("page 0 was already released", error.getMessage());
            assertThrows(IllegalStateException.class, pinned::markDirty);
        }
    }

    /** Finds the bug this test is named after: someone pinned a page and never released it. */
    @Test
    void aForgottenPageIsNamedOnFlushAndCloseButNothingIsLost() {
        var pool = pool(3, 3);
        change(pool, 0);
        var forgotten = pool.pin(2);
        forgotten.page().insert(new byte[] {1});
        forgotten.markDirty();

        var onFlush = assertThrows(IllegalStateException.class, pool::flush);
        assertEquals("pages [2] are still pinned", onFlush.getMessage());
        storage.keepBytesAfterClose = true;
        var onClose = assertThrows(IllegalStateException.class, pool::close);
        assertEquals("pages [2] are still pinned", onClose.getMessage());

        assertTrue(storage.closed);
        assertEquals(1, rowsStoredIn(0));
        assertEquals(1, rowsStoredIn(2));
    }

    @Test
    void aChangeThatWasNotMarkedIsReportedAndNotDropped() {
        var pool = pool(1, 2);
        try (var pinned = pool.pin(0)) {
            pinned.page().insert(new byte[] {1});
        }
        var error = assertThrows(IllegalStateException.class, () -> pool.pin(1));
        assertEquals("page 0 was changed but not marked dirty", error.getMessage());
        assertThrows(IllegalStateException.class, pool::close);
        assertTrue(storage.closed);
    }

    @Test
    void anUnknownPageDoesNotPushAnotherOneOut() {
        try (var pool = pool(1, 1)) {
            visit(pool, 0);
            events.clear();
            assertThrows(IllegalArgumentException.class, () -> pool.pin(1));
            assertThrows(IllegalArgumentException.class, () -> pool.pin(-1));
            visit(pool, 0);
            assertEquals(List.of(new PoolHit(0, 0)), events);
        }
    }

    @Test
    void aFailedReadLeavesTheFrameFree() {
        try (var pool = pool(1, 2)) {
            byte[] damaged = new byte[Storage.PAGE_SIZE];
            storage.write(1, damaged);
            assertThrows(DamagedPageException.class, () -> pool.pin(1));
            assertThrows(DamagedPageException.class, () -> pool.pin(1));
            assertEquals(List.of(), pool.pinnedPages());
            visit(pool, 0);
        }
    }

    @Test
    void aFailedWriteKeepsTheChangeInMemory() {
        try (var pool = pool(1, 2)) {
            change(pool, 0);
            storage.failWrites = true;
            assertThrows(IllegalStateException.class, () -> pool.pin(1));
            assertThrows(IllegalStateException.class, pool::flush);
            storage.failWrites = false;
            try (var pinned = pool.pin(0)) {
                assertEquals(1, pinned.page().slotCount());
            }
            visit(pool, 1);
            assertEquals(1, rowsStoredIn(0));
        }
    }

    @Test
    void closingReleasesTheStorageEvenIfAWriteFails() {
        var pool = pool(1, 1);
        change(pool, 0);
        storage.failWrites = true;
        assertThrows(IllegalStateException.class, pool::close);
        assertTrue(storage.closed);
    }

    @Test
    void aPoolNeedsAFrame() {
        assertThrows(IllegalArgumentException.class, () -> pool(0, 0));
    }

    /** Page 0 is wanted again and again. Under LRU, reading pages 1 to 9 would push it out. */
    @Test
    void aScanDoesNotPushOutAPopularPage() {
        try (var pool = pool(4, 10)) {
            visit(pool, 0, 1, 0);
            events.clear();
            for (int id = 1; id < 10; id++) visit(pool, id, id, id); // Once for each of 3 rows.
            visit(pool, 0);
            assertEquals(new PoolHit(0, 0), events.getLast());
        }
    }

    /**
     * The rule the log will need on Day 14: a changed page reaches storage from one place only. A
     * write that did not come from a write-back, or from adding an empty page, breaks it.
     */
    @Test
    void everyWriteComesFromAWriteBackOrANewPage() {
        var random = new Random(14);
        try (var pool = pool(4, 10)) {
            for (int i = 0; i < 5_000; i++) {
                switch (random.nextInt(20)) {
                    case 0 -> pool.allocate().close();
                    case 1 -> pool.flush();
                    default -> {
                        int id = random.nextInt(pool.pageCount());
                        if (random.nextBoolean()) change(pool, id);
                        else visit(pool, id);
                    }
                }
            }
            change(pool, 0); // So that closing has something to write.
        }
        Set<Reason> reasons = new HashSet<>();
        int writes = 0;
        for (int i = 0; i < events.size(); i++) {
            if (!(events.get(i) instanceof PageWrite write)) continue;
            writes++;
            switch (events.get(i - 1)) {
                case PoolWriteBack back -> {
                    assertEquals(back.page(), write.page());
                    reasons.add(back.reason());
                }
                case PoolNew added -> assertEquals(added.page(), write.page());
                default -> throw new AssertionError(write + " came after " + events.get(i - 1));
            }
        }
        assertTrue(writes > 1_000, "only " + writes + " writes");
        assertEquals(Set.of(Reason.values()), reasons);
    }

    /** Memory that can refuse writes, and can be looked at after it was closed. */
    private static final class FlakyStorage implements Storage {
        private final MemoryStorage memory = new MemoryStorage();
        boolean failWrites;
        boolean keepBytesAfterClose;
        boolean closed;

        @Override
        public int pageCount() {
            return memory.pageCount();
        }

        @Override
        public int allocate() {
            return memory.allocate();
        }

        @Override
        public void read(int pageId, byte[] target) {
            memory.read(pageId, target);
        }

        @Override
        public void write(int pageId, byte[] source) {
            if (failWrites) throw new IllegalStateException("the disk refused");
            memory.write(pageId, source);
        }

        @Override
        public void flush() {
            memory.flush();
        }

        @Override
        public void close() {
            closed = true;
            if (!keepBytesAfterClose) memory.close();
        }
    }
}
