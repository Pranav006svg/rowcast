package rowcast.storage;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Random;
import java.util.TreeMap;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class PageTest {
    private final Page page = new Page();

    @BeforeEach
    void emptyPage() {
        page.format(3);
    }

    private static byte[] rowOf(int length, int value) {
        byte[] row = new byte[length];
        Arrays.fill(row, (byte) value);
        return row;
    }

    private byte[] read(int slot) {
        byte[] row = new byte[page.row(slot).remaining()];
        page.row(slot).get(row);
        return row;
    }

    @Test
    void rowsAreFoundByTheirSlot() {
        assertEquals(0, page.insert(rowOf(10, 1)));
        assertEquals(1, page.insert(rowOf(20, 2)));
        assertArrayEquals(rowOf(10, 1), read(0));
        assertArrayEquals(rowOf(20, 2), read(1));
        assertEquals(4096 - 36 - 2 * 4 - 30, page.freeSpace());
    }

    @Test
    void rowsKeepTheirSlotWhenTheyMove() {
        for (int i = 0; i < 4; i++) assertEquals(i, page.insert(rowOf(1000, i)));
        page.remove(0);
        page.remove(2);
        // 1,500 bytes fit only after rows 1 and 3 have been moved together.
        assertEquals(0, page.insert(rowOf(1500, 9)));
        assertArrayEquals(rowOf(1500, 9), read(0));
        assertArrayEquals(rowOf(1000, 1), read(1));
        assertFalse(page.hasRow(2));
        assertArrayEquals(rowOf(1000, 3), read(3));
    }

    @Test
    void theLargestRowFitsExactlyAndOneMoreByteIsAnError() {
        assertThrows(RowTooLargeException.class, () -> page.insert(rowOf(Page.MAX_ROW + 1, 1)));
        assertEquals(0, page.insert(rowOf(Page.MAX_ROW, 1)));
        assertEquals(0, page.freeSpace());
        assertEquals(-1, page.insert(rowOf(1, 1)));
        assertArrayEquals(rowOf(Page.MAX_ROW, 1), read(0));
    }

    @Test
    void askingForAMissingRowIsAnError() {
        page.insert(rowOf(5, 1));
        page.remove(0);
        for (int slot : new int[] {-1, 0, 1}) {
            assertThrows(IllegalArgumentException.class, () -> page.row(slot));
            assertThrows(IllegalArgumentException.class, () -> page.remove(slot));
        }
    }

    /** The same, for a page that keeps its rows in order and so changes slot numbers. */
    @Test
    void randomChangesInOrderMatchAList() {
        var random = new Random(20261226);
        var expected = new ArrayList<byte[]>();
        int full = 0;
        for (int step = 0; step < 20_000; step++) {
            if (random.nextInt(100) < 55) {
                byte[] row = new byte[1 + random.nextInt(random.nextInt(10) == 0 ? 1500 : 150)];
                random.nextBytes(row);
                int slot = random.nextInt(expected.size() + 1);
                boolean fits = row.length + 4 <= page.freeSpace();
                assertEquals(fits, page.insertAt(slot, row));
                if (fits) expected.add(slot, row);
                else full++;
            } else if (!expected.isEmpty()) {
                int slot = random.nextInt(expected.size());
                page.removeAt(slot);
                expected.remove(slot);
            }
            assertEquals(expected.size(), page.slotCount());
            int used = 36;
            for (int slot = 0; slot < expected.size(); slot++) {
                assertArrayEquals(expected.get(slot), read(slot));
                used += 4 + expected.get(slot).length;
            }
            assertEquals(4096 - used, page.freeSpace());
        }
        assertTrue(full > 100, "the page was rarely full, so rows rarely had to move");
    }

    @Test
    void aReusedPageIsEmptyAndKeepsItsNumber() {
        page.reuse(PageType.TREE, 7);
        page.insert(rowOf(100, 1));
        page.setLevel(2);
        page.setNext(8);
        page.setLink(9);
        page.reuse(PageType.ROWS, 5);
        assertEquals(3, page.number());
        assertEquals(PageType.ROWS, page.type());
        assertEquals(5, page.owner());
        assertEquals(0, page.level() + page.next() + page.link() + page.slotCount());
        assertEquals(Page.CAPACITY, page.freeSpace());
    }

    /** Compares the page with a plain map after every one of many random inserts and removes. */
    @Test
    void randomChangesMatchAMap() {
        var random = new Random(20261223);
        var expected = new TreeMap<Integer, byte[]>();
        int full = 0;
        for (int step = 0; step < 20_000; step++) {
            if (random.nextInt(100) < 55) {
                byte[] row = new byte[1 + random.nextInt(random.nextInt(10) == 0 ? 1500 : 150)];
                random.nextBytes(row);
                int free = page.freeSpace();
                int slot = page.insert(row);
                if (slot < 0) {
                    full++;
                    assertTrue(row.length + 4 > free, "refused a row that fits");
                } else {
                    assertFalse(expected.containsKey(slot), "slot was already taken");
                    expected.put(slot, row);
                }
            } else if (!expected.isEmpty()) {
                Integer slot = expected.ceilingKey(random.nextInt(expected.lastKey() + 1));
                page.remove(slot);
                expected.remove(slot);
            }
            int used = 36 + 4 * page.slotCount();
            for (int slot = 0; slot < page.slotCount(); slot++) {
                assertEquals(expected.containsKey(slot), page.hasRow(slot));
                if (!page.hasRow(slot)) continue;
                assertArrayEquals(expected.get(slot), read(slot));
                used += expected.get(slot).length;
            }
            assertEquals(4096 - used, page.freeSpace());
        }
        assertTrue(full > 100, "the page was rarely full, so rows rarely had to move");
        assertEquals(3, page.number());
    }
}
