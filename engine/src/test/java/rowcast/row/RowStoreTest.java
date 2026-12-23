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
import rowcast.storage.DamagedPageException;
import rowcast.storage.MemoryStorage;
import rowcast.storage.Pager;
import rowcast.storage.RowTooLargeException;
import rowcast.storage.Storage;
import rowcast.trace.Trace;
import rowcast.trace.TraceEvent;
import rowcast.trace.TraceEvent.PageRead;
import rowcast.trace.TraceEvent.PageWrite;
import rowcast.trace.TraceEvent.RowDelete;
import rowcast.trace.TraceEvent.RowInsert;

class RowStoreTest {
    private static final long SEED = 20261223;

    @TempDir Path folder;

    private static RowStore rowsIn(Storage storage) {
        return new RowStore(new Pager(storage, Trace.OFF), Trace.OFF);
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

        try (var storage = new FileStorage(file)) {
            var rows = rowsIn(storage);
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

        try (var storage = new FileStorage(file)) {
            assertTrue(storage.pageCount() > 100, "too few pages to mean anything");
            var rows = rowsIn(storage);
            expected.forEach((address, row) -> assertEquals(row, rows.read(address)));
            Map<RowAddress, Row> found = new LinkedHashMap<>();
            rows.forEach(found::put);
            assertEquals(expected, found);
        }
    }

    @Test
    void oneChangedByteInTheFileIsCaught() throws Exception {
        Path file = folder.resolve("damaged.db");
        RowAddress first, last;
        try (var storage = new FileStorage(file)) {
            var rows = rowsIn(storage);
            first = rows.insert(1, twoValues(1, "Chennai"));
            do last = rows.insert(1, twoValues(2, "Madurai"));
            while (last.page() == 0);
        }
        byte[] bytes = Files.readAllBytes(file);
        int at = new String(bytes, "ISO-8859-1").indexOf("Chennai");
        bytes[at] = 'K';
        Files.write(file, bytes);

        try (var storage = new FileStorage(file)) {
            var rows = rowsIn(storage);
            var error = assertThrows(DamagedPageException.class, () -> rows.read(first));
            assertTrue(error.getMessage().startsWith("page 0 is damaged"), error.getMessage());
            assertEquals(twoValues(2, "Madurai"), rows.read(last).values()); // Page 1 is fine.
        }
    }

    @Test
    void deletingMarksTheRowAndKeepsItsValues() {
        var rows = rowsIn(new MemoryStorage());
        var address = rows.insert(5, twoValues(1, "Chennai"));
        rows.delete(6, address);
        assertEquals(new Row(5, 6, twoValues(1, "Chennai")), rows.read(address));
        assertThrows(IllegalStateException.class, () -> rows.delete(7, address));
        assertEquals(6, rows.read(address).deletedBy());
    }

    @Test
    void aRowThatIsTooBigChangesNothing() {
        var storage = new MemoryStorage();
        var rows = rowsIn(storage);
        assertThrows(
                RowTooLargeException.class, () -> rows.insert(1, twoValues(1, "x".repeat(5000))));
        assertEquals(0, storage.pageCount());
    }

    @Test
    void everyStepIsTracedInOrder() {
        List<TraceEvent> events = new ArrayList<>();
        var trace = Trace.to(events::add);
        var rows = new RowStore(new Pager(new MemoryStorage(), trace), trace);
        var address = rows.insert(5, twoValues(1, "Chennai"));
        rows.delete(6, address);
        assertEquals(
                List.of(
                        new PageWrite(0), // The new, empty page.
                        new PageWrite(0),
                        new RowInsert(0, 0, 37, 5),
                        new PageRead(0),
                        new PageWrite(0),
                        new RowDelete(0, 0, 6)),
                events);
    }

    /** The exact bytes of a page. If this fails, files written by older versions are unreadable. */
    @Test
    void theFileFormatHasNotChanged() {
        var storage = new MemoryStorage();
        var rows = rowsIn(storage);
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
        rows.delete(6, new RowAddress(0, 1));
        byte[] page = new byte[Storage.PAGE_SIZE];
        storage.read(0, page);

        String header =
                "a4e79ef8" // checksum
                        + "00000000" // page number 0
                        + "0000000000000000" // log position
                        + "0002 0fb1 0000 0000" // 2 slots, rows start at 4017, no gaps, unused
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
