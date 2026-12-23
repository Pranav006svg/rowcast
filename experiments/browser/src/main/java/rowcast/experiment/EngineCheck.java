package rowcast.experiment;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.zip.CRC32;
import rowcast.row.Row;
import rowcast.row.RowAddress;
import rowcast.row.RowStore;
import rowcast.row.Value;
import rowcast.storage.DamagedPageException;
import rowcast.storage.MemoryStorage;
import rowcast.storage.Page;
import rowcast.storage.Pager;
import rowcast.storage.RowTooLargeException;
import rowcast.storage.Storage;
import rowcast.trace.Trace;
import rowcast.trace.TraceEvent;

/** Runs the real page and row code, not a copy of it, so both platforms can be compared. */
final class EngineCheck {
    private static final int ROWS = 5_000;

    private EngineCheck() {}

    static List<String> results() {
        var out = new ArrayList<String>();
        var events = new int[4];
        var trace = Trace.to(event -> events[kind(event)]++);
        var storage = new MemoryStorage();
        var rows = new RowStore(new Pager(storage, trace), trace);

        var addresses = new ArrayList<RowAddress>();
        var expected = new ArrayList<Row>();
        int seed = 20261223;
        for (int i = 1; i <= ROWS; i++) {
            seed = Work.next(seed);
            List<Value> values = values(i, seed);
            addresses.add(rows.insert(i, values));
            expected.add(new Row(i, 0, values));
        }
        for (int i = 0; i < ROWS; i += 3) {
            rows.delete(ROWS + 1, addresses.get(i));
            expected.set(i, new Row(i + 1, ROWS + 1, expected.get(i).values()));
        }

        int same = 0;
        for (int i = 0; i < ROWS; i++) {
            if (rows.read(addresses.get(i)).equals(expected.get(i))) same++;
        }
        out.add("engine rows read back " + same + " of " + ROWS);
        out.add("engine pages " + storage.pageCount() + " bytes " + checksum(storage));
        out.add("engine last row " + rows.read(addresses.getLast()));
        out.add("engine reads, writes, inserts, deletes " + Arrays.toString(events));
        out.add("engine moved rows " + movedRows());
        out.add("engine too big: " + tooBig(rows));
        out.add("engine half a character: " + halfACharacter(rows));
        out.add("engine damage: " + damage(storage, rows));
        return out;
    }

    private static List<Value> values(int i, int seed) {
        var digits = BigInteger.valueOf(seed).multiply(BigInteger.valueOf(1L << 50));
        return List.of(
                new Value.Int((long) seed * i),
                new Value.Decimal(new BigDecimal(digits, seed & 7)),
                (seed & 16) == 0 ? Value.NULL : new Value.Text("é சென்னை 🚆 " + seed),
                new Value.Bool((seed & 32) == 0),
                new Value.Date(LocalDate.ofEpochDay(seed % 50_000)));
    }

    private static int kind(TraceEvent event) {
        return switch (event) {
            case TraceEvent.PageRead read -> 0;
            case TraceEvent.PageWrite write -> 1;
            case TraceEvent.RowInsert insert -> 2;
            case TraceEvent.RowDelete delete -> 3;
        };
    }

    private static String checksum(Storage storage) {
        var crc = new CRC32();
        byte[] page = new byte[Storage.PAGE_SIZE];
        for (int id = 0; id < storage.pageCount(); id++) {
            storage.read(id, page);
            crc.update(page, 0, page.length);
        }
        return Long.toHexString(crc.getValue());
    }

    /** Fills a page, removes every second row, and adds one that only fits after a clean-up. */
    private static String movedRows() {
        var page = new Page();
        new Pager(new MemoryStorage(), Trace.OFF).allocate(page);
        for (byte i = 0; i < 40; i++) {
            byte[] row = new byte[96];
            Arrays.fill(row, i);
            page.insert(row);
        }
        for (int slot = 0; slot < 40; slot += 2) page.remove(slot);
        int slot = page.insert(new byte[1500]);
        int kept = 0;
        for (int i = 1; i < 40; i += 2) {
            if (page.row(i).get(0) == i && page.row(i).get(95) == i) kept++;
        }
        return "slot " + slot + ", kept " + kept + ", free " + page.freeSpace();
    }

    private static String tooBig(RowStore rows) {
        try {
            rows.insert(1, List.of(new Value.Text("x".repeat(5_000))));
            return "missed";
        } catch (RowTooLargeException e) {
            return e.getMessage();
        }
    }

    private static String halfACharacter(RowStore rows) {
        int refused = 0;
        for (String text : List.of("broken \ud83d", "\ud83d broken", "\ude86")) {
            try {
                rows.insert(1, List.of(new Value.Text(text)));
            } catch (IllegalArgumentException e) {
                refused++;
            }
        }
        return "refused " + refused + " of 3";
    }

    private static String damage(Storage storage, RowStore rows) {
        byte[] page = new byte[Storage.PAGE_SIZE];
        storage.read(2, page);
        page[4000] ^= 1;
        storage.write(2, page);
        try {
            rows.read(new RowAddress(2, 0));
            return "missed";
        } catch (DamagedPageException e) {
            return e.getMessage();
        }
    }
}
