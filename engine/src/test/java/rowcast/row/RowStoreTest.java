package rowcast.row;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import rowcast.disk.FileStorage;
import rowcast.storage.BufferPool;
import rowcast.storage.DamagedPageException;
import rowcast.storage.MemoryStorage;
import rowcast.storage.PageSpace;
import rowcast.storage.RowTooLargeException;
import rowcast.storage.Storage;
import rowcast.trace.Trace;
import rowcast.trace.TraceEvent;
import rowcast.trace.TraceEvent.PoolHit;
import rowcast.trace.TraceEvent.RowDelete;
import rowcast.trace.TraceEvent.RowInsert;

class RowStoreTest {
    private static final long SEED = 20261223;
    private static final int TABLE = 1; // Page 0 belongs to the file.

    @TempDir Path folder;

    private static BufferPool poolOf(int frames, Storage storage) {
        return new BufferPool(storage, frames, Trace.OFF);
    }

    /** The table in this file, which is the only thing in it. Made if the file is new. */
    private static RowStore rowsIn(BufferPool pool) {
        return rowsIn(pool, Trace.OFF);
    }

    private static RowStore rowsIn(BufferPool pool, Trace trace) {
        boolean isNew = pool.pageCount() == 0;
        var space = new PageSpace(pool, trace);
        return isNew ? RowStore.create(space, trace) : new RowStore(space, TABLE, trace);
    }

    private static List<Value> twoValues(int id, String city) {
        return List.of(new Value.Int(id), new Value.Text(city));
    }

    private static Value randomValue(Random random) {
        return switch (random.nextInt(6)) {
            case 0 -> Value.NULL;
            case 1 -> new Value.Int(random.nextLong() >> random.nextInt(64));
            case 2 -> {
                var digits = new BigInteger(random.nextInt(120), random);
                if (random.nextBoolean()) digits = digits.negate();
                yield new Value.Decimal(new BigDecimal(digits, random.nextInt(12)));
            }
            case 3 -> new Value.Text(randomText(random));
            case 4 -> new Value.Bool(random.nextBoolean());
            default -> new Value.Date(LocalDate.ofEpochDay(random.nextInt(80_000) - 30_000));
        };
    }

    private static String randomText(Random random) {
        // Mostly short, sometimes long. Letters that take 1, 2, 3 and 4 bytes.
        int length = random.nextInt(random.nextInt(20) == 0 ? 400 : 30);
        var letters = new String[] {"a", "z", " ", "é", "ச", "🚆"};
        var text = new StringBuilder();
        for (int i = 0; i < length; i++) text.append(letters[random.nextInt(letters.length)]);
        return text.toString();
    }

    @Test
    void randomRowsSurviveAWriteCloseAndReopen() {
        var random = new Random(SEED);
        Path file = folder.resolve("rows.db");
        Map<RowAddress, Row> expected = new LinkedHashMap<>();

        try (var pool = poolOf(10, new FileStorage(file))) {
            var rows = rowsIn(pool);
            for (int i = 1; i <= 10_000; i++) {
                List<Value> values = new ArrayList<>();
                for (int n = random.nextInt(9); n > 0; n--) values.add(randomValue(random));
                var address = rows.insert(i, values);
                assertEquals(null, expected.put(address, new Row(i, 0, values)), "address reused");
            }
            for (var address : List.copyOf(expected.keySet())) {
                if (random.nextInt(4) > 0) continue;
                Row row = expected.get(address);
                rows.delete(20_000, address);
                expected.put(address, new Row(row.createdBy(), 20_000, row.values()));
            }
        }

        try (var pool = poolOf(10, new FileStorage(file))) {
            assertTrue(pool.pageCount() >= 100, "the table must be ten times larger than the pool");
            var rows = rowsIn(pool);
            expected.forEach((address, row) -> assertEquals(row, rows.read(address)));
            Map<RowAddress, Row> found = new LinkedHashMap<>();
            rows.forEach(found::put);
            assertEquals(expected, found);
        }
    }

    /**
     * Random work on a pool of 3 pages must give the same answers as a simple map, also after
     * flushing, closing and reopening. After every step, no page may be left pinned.
     */
    @Test
    void aTinyPoolMatchesASimpleModel() {
        var random = new Random(SEED);
        Path file = folder.resolve("model.db");
        Map<RowAddress, Row> model = new LinkedHashMap<>();
        List<RowAddress> addresses = new ArrayList<>();
        int pages = 0;

        for (int session = 1; session <= 10; session++) {
            try (var pool = poolOf(3, new FileStorage(file))) {
                var rows = rowsIn(pool);
                assertEquals(model, everyRowIn(rows));
                for (int step = 0; step < 3_000; step++) {
                    int action = random.nextInt(100);
                    if (addresses.isEmpty() || action < 40) {
                        List<Value> values = new ArrayList<>();
                        for (int n = random.nextInt(9); n > 0; n--) values.add(randomValue(random));
                        var address = rows.insert(session, values);
                        assertEquals(null, model.put(address, new Row(session, 0, values)));
                        addresses.add(address);
                    } else if (action < 99) {
                        var address = addresses.get(random.nextInt(addresses.size()));
                        Row row = model.get(address);
                        if (action < 85) {
                            assertEquals(row, rows.read(address));
                        } else if (row.deletedBy() == 0) {
                            rows.delete(session, address);
                            model.put(address, new Row(row.createdBy(), session, row.values()));
                        } else {
                            assertThrows(
                                    IllegalStateException.class, () -> rows.delete(99, address));
                        }
                    } else {
                        pool.flush();
                    }
                    assertEquals(List.of(), pool.pinnedPages());
                }
                assertEquals(model, everyRowIn(rows));
                pages = pool.pageCount();
            }
        }
        assertTrue(pages >= 30, "the table must be ten times larger than the pool: " + pages);
    }

    private static Map<RowAddress, Row> everyRowIn(RowStore rows) {
        Map<RowAddress, Row> found = new LinkedHashMap<>();
        rows.forEach(found::put);
        return found;
    }

    /** Failing is when a page is most easily forgotten, so every way to fail is tried here. */
    @Test
    void noPageStaysPinnedWhenAnOperationFails() {
        var storage = new MemoryStorage();
        try (var pool = poolOf(2, storage)) {
            var rows = rowsIn(pool);
            var address = rows.insert(1, twoValues(1, "Chennai"));
            while (pool.pageCount() < 5) rows.insert(1, twoValues(2, "Madurai"));
            rows.delete(2, address);
            pool.flush();
            storage.write(2, new byte[Storage.PAGE_SIZE]); // Damages page 2.

            var noSlot = new RowAddress(TABLE, 999);
            List<Runnable> failures =
                    List.of(
                            () -> rows.insert(1, twoValues(1, "x".repeat(5000))),
                            () -> rows.insert(0, twoValues(1, "Chennai")),
                            () -> rows.read(noSlot),
                            () -> rows.read(new RowAddress(9, 0)),
                            () -> rows.read(new RowAddress(2, 0)),
                            () -> rows.read(new RowAddress(0, 0)), // Not a page of this table.
                            () -> rows.delete(3, noSlot),
                            () -> rows.delete(3, address),
                            () -> rows.forEach((at, row) -> {}),
                            () ->
                                    rows.forEach((at, row) -> {
                                        throw new IllegalStateException("visitor gave up");
                                    }));
            for (int i = 0; i < failures.size(); i++) {
                Runnable failure = failures.get(i);
                assertThrows(RuntimeException.class, failure::run, "case " + i);
                assertEquals(List.of(), pool.pinnedPages(), "case " + i);
            }
        }
    }

    @Test
    void aVisitorMayUseTheStoreEvenIfThePoolHasOnePage() {
        try (var pool = poolOf(1, new MemoryStorage())) {
            var rows = rowsIn(pool);
            while (pool.pageCount() < 4) rows.insert(1, twoValues(1, "Chennai"));
            rows.forEach((address, row) -> rows.delete(2, address));
            rows.forEach((address, row) -> assertEquals(2, row.deletedBy()));
        }
    }

    @Test
    void oneChangedByteInTheFileIsCaught() throws Exception {
        Path file = folder.resolve("damaged.db");
        RowAddress first, last;
        try (var pool = poolOf(2, new FileStorage(file))) {
            var rows = rowsIn(pool);
            first = rows.insert(1, twoValues(1, "Madurai"));
            do last = rows.insert(1, twoValues(2, "Chennai"));
            while (last.page() == TABLE);
        }
        var damaged = last;
        byte[] bytes = Files.readAllBytes(file);
        int at = new String(bytes, "ISO-8859-1").lastIndexOf("Chennai");
        bytes[at] = 'K';
        Files.write(file, bytes);

        try (var pool = poolOf(2, new FileStorage(file))) {
            var rows = rowsIn(pool);
            var error = assertThrows(DamagedPageException.class, () -> rows.read(damaged));
            assertTrue(error.getMessage().startsWith("page 2 is damaged"), error.getMessage());
            assertEquals(twoValues(1, "Madurai"), rows.read(first).values()); // Page 1 is fine.
        }
    }

    @Test
    void deletingMarksTheRowAndKeepsItsValues() {
        var rows = rowsIn(poolOf(1, new MemoryStorage()));
        var address = rows.insert(5, twoValues(1, "Chennai"));
        rows.delete(6, address);
        assertEquals(new Row(5, 6, twoValues(1, "Chennai")), rows.read(address));
        assertThrows(IllegalStateException.class, () -> rows.delete(7, address));
        assertEquals(6, rows.read(address).deletedBy());
    }

    @Test
    void aRowThatIsTooBigChangesNothing() {
        var storage = new MemoryStorage();
        var rows = rowsIn(poolOf(1, storage));
        int before = storage.pageCount();
        assertThrows(
                RowTooLargeException.class, () -> rows.insert(1, twoValues(1, "x".repeat(5000))));
        assertEquals(before, storage.pageCount());
    }

    @Test
    void everyStepIsTracedInOrder() {
        List<TraceEvent> events = new ArrayList<>();
        var trace = Trace.to(events::add);
        var rows = rowsIn(new BufferPool(new MemoryStorage(), 2, trace), trace);
        events.clear(); // Setting up the file and the table has a test of its own.
        var address = rows.insert(5, twoValues(1, "Chennai"));
        rows.delete(6, address);
        assertEquals(
                List.of(
                        new PoolHit(TABLE, 1), // Which page is the last one?
                        new PoolHit(TABLE, 1),
                        new RowInsert(TABLE, 0, 37, 5),
                        new PoolHit(TABLE, 1),
                        new RowDelete(TABLE, 0, 6)),
                events);
    }

    /** The exact bytes of a page. If this fails, files written by older versions are unreadable. */
    @Test
    void theFileFormatHasNotChanged() {
        var storage = new MemoryStorage();
        var pool = poolOf(1, storage);
        var rows = rowsIn(pool);
        rows.insert(
                5,
                List.of(
                        new Value.Int(1),
                        new Value.Text("Chennai"),
                        new Value.Decimal(new BigDecimal("12.50"))));
        rows.insert(
                5,
                List.of(
                        new Value.Int(2),
                        Value.NULL,
                        new Value.Bool(true),
                        new Value.Date(LocalDate.of(2026, 12, 23))));
        rows.delete(6, new RowAddress(TABLE, 1));
        pool.flush();
        byte[] page = new byte[Storage.PAGE_SIZE];
        storage.read(TABLE, page);

        String header =
                "b46b560a" // checksum
                        + "00000001" // page number 1
                        + "0000000000000000" // log position
                        + "0002 0fb1 0000" // 2 slots, rows start at 4017, no gaps
                        + "02 00" // a page of rows, level 0
                        + "00000001 00000000 00000001" // owner 1, no next page, last page 1
                        + "0fd4 002c" // slot 0: byte 4052, 44 bytes long
                        + "0fb1 0023"; // slot 1: byte 4017, 35 bytes long
        String secondRow =
                "0000000000000005 0000000000000006 0004" // created by 5, deleted by 6, 4 values
                        + "01 0000000000000002" // integer 2
                        + "00" // null
                        + "04 01" // true
                        + "05 0000514a"; // date, 20,810 days after 1 January 1970
        String firstRow =
                "0000000000000005 0000000000000000 0003" // created by 5, not deleted, 3 values
                        + "01 0000000000000001" // integer 1
                        + "03 0007 4368656e6e6169" // text, 7 bytes, Chennai
                        + "02 0002 0002 04e2"; // decimal, scale 2, 2 bytes, 1250
        var expected = ByteBuffer.allocate(Storage.PAGE_SIZE);
        expected.put(0, hex(header)).put(4017, hex(secondRow)).put(4052, hex(firstRow));
        assertArrayEquals(expected.array(), page);
    }

    private static byte[] hex(String text) {
        return HexFormat.of().parseHex(text.replace(" ", ""));
    }
}
