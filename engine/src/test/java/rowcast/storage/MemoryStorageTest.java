package rowcast.storage;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

class MemoryStorageTest {
    private final Storage storage = new MemoryStorage();

    private static byte[] pageOf(int value) {
        byte[] page = new byte[Storage.PAGE_SIZE];
        Arrays.fill(page, (byte) value);
        return page;
    }

    private byte[] read(int pageId) {
        byte[] page = new byte[Storage.PAGE_SIZE];
        storage.read(pageId, page);
        return page;
    }

    @Test
    void newPagesAreNumberedFromZeroAndStartEmpty() {
        assertEquals(0, storage.allocate());
        assertEquals(1, storage.allocate());
        assertEquals(2, storage.pageCount());
        assertArrayEquals(pageOf(0), read(1));
    }

    @Test
    void writesToOnePageLeaveTheOthersAlone() {
        storage.allocate();
        storage.allocate();
        storage.write(0, pageOf(7));
        assertArrayEquals(pageOf(7), read(0));
        assertArrayEquals(pageOf(0), read(1));
    }

    @Test
    void changingABufferDoesNotChangeStoredBytesUntilItIsWritten() {
        storage.allocate();
        byte[] buffer = pageOf(1);
        storage.write(0, buffer);
        buffer[0] = 99;
        assertArrayEquals(pageOf(1), read(0));
        read(0)[0] = 99;
        assertArrayEquals(pageOf(1), read(0));
    }

    @Test
    void rejectsUnknownPagesAndWrongSizes() {
        storage.allocate();
        assertThrows(IllegalArgumentException.class, () -> storage.read(1, pageOf(0)));
        assertThrows(IllegalArgumentException.class, () -> storage.write(-1, pageOf(0)));
        assertThrows(IllegalArgumentException.class, () -> storage.write(0, new byte[10]));
    }
}
