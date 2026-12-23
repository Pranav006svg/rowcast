package rowcast.storage;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Arrays;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** What every storage must do. Each kind of storage runs these same tests. */
public abstract class StorageContract {
    protected Storage storage;

    protected abstract Storage open();

    @BeforeEach
    void openStorage() {
        storage = open();
    }

    @AfterEach
    void closeStorage() {
        storage.close();
    }

    protected static byte[] pageOf(int value) {
        byte[] page = new byte[Storage.PAGE_SIZE];
        Arrays.fill(page, (byte) value);
        return page;
    }

    protected byte[] read(int pageId) {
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

    @Test
    void flushingKeepsEveryPage() {
        storage.allocate();
        storage.write(0, pageOf(5));
        storage.flush();
        assertArrayEquals(pageOf(5), read(0));
    }

    @Test
    void aClosedStorageRefusesWorkButCanBeClosedAgain() {
        storage.allocate();
        storage.close();
        storage.close();
        assertThrows(IllegalStateException.class, () -> storage.read(0, pageOf(0)));
        assertThrows(IllegalStateException.class, () -> storage.write(0, pageOf(0)));
        assertThrows(IllegalStateException.class, storage::allocate);
        assertThrows(IllegalStateException.class, storage::pageCount);
        assertThrows(IllegalStateException.class, storage::flush);
    }
}
