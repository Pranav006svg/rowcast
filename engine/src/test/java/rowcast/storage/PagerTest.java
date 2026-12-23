package rowcast.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.management.ThreadMXBean;
import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;
import rowcast.trace.Trace;
import rowcast.trace.TraceEvent;
import rowcast.trace.TraceEvent.PageRead;
import rowcast.trace.TraceEvent.PageWrite;

class PagerTest {
    private final Storage storage = new MemoryStorage();
    private final Page page = new Page();

    @Test
    void anyChangedByteIsCaughtWhereverItIs() {
        var pager = new Pager(storage, Trace.OFF);
        var random = new Random(4096);
        pager.allocate(page);
        page.insert("a row".getBytes());
        pager.write(page);

        byte[] raw = new byte[Storage.PAGE_SIZE];
        storage.read(0, raw);
        for (int i = 0; i < raw.length; i++) {
            byte good = raw[i];
            raw[i] ^= (byte) (1 + random.nextInt(255));
            storage.write(0, raw);
            assertThrows(DamagedPageException.class, () -> pager.read(0, page), "byte " + i);
            raw[i] = good;
        }
        storage.write(0, raw);
        pager.read(0, page);
    }

    @Test
    void aGoodPageInTheWrongPlaceIsCaught() {
        var pager = new Pager(storage, Trace.OFF);
        pager.allocate(page);
        pager.allocate(page);
        byte[] second = new byte[Storage.PAGE_SIZE];
        storage.read(1, second);
        storage.write(0, second);
        var error = assertThrows(DamagedPageException.class, () -> pager.read(0, page));
        assertEquals("page 0 is damaged: it holds page 1", error.getMessage());
    }

    @Test
    void readsAndWritesAreTraced() {
        List<TraceEvent> events = new ArrayList<>();
        var pager = new Pager(storage, Trace.to(events::add));
        pager.allocate(page);
        pager.read(0, page);
        assertEquals(List.of(new PageWrite(0), new PageRead(0)), events);
    }

    /** With tracing off, no event is even created: 100,000 reads must not use up memory. */
    @Test
    void tracingCreatesNothingWhenItIsOff() {
        int reads = 100_000;
        var off = new Pager(storage, Trace.OFF);
        var on = new Pager(storage, Trace.to(event -> latest = event));
        off.allocate(page);
        bytesCreatedBy(on, 1_000);
        bytesCreatedBy(off, 1_000);
        assertTrue(bytesCreatedBy(on, reads) >= 16L * reads, "the measurement does not work");
        long created = bytesCreatedBy(off, reads);
        assertTrue(created < reads, created + " bytes created with tracing off");
    }

    private TraceEvent latest;

    private long bytesCreatedBy(Pager pager, int reads) {
        var threads = (ThreadMXBean) ManagementFactory.getThreadMXBean();
        long before = threads.getCurrentThreadAllocatedBytes();
        for (int i = 0; i < reads; i++) pager.read(0, page);
        return threads.getCurrentThreadAllocatedBytes() - before;
    }
}
