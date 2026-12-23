package rowcast.disk;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import rowcast.storage.Storage;
import rowcast.storage.StorageContract;

class FileStorageTest extends StorageContract {
    @TempDir Path folder;

    @Override
    protected Storage open() {
        return new FileStorage(folder.resolve("pages.db"));
    }

    @Test
    void pagesAreStillThereAfterReopening() {
        storage.allocate();
        storage.allocate();
        storage.write(1, pageOf(9));
        storage.close();

        storage = open();
        assertEquals(2, storage.pageCount());
        assertArrayEquals(pageOf(0), read(0));
        assertArrayEquals(pageOf(9), read(1));
        assertEquals(2, storage.allocate());
    }

    @Test
    void pageNumberTimesPageSizeIsThePositionInTheFile() throws IOException {
        storage.allocate();
        storage.allocate();
        storage.write(1, pageOf(9));
        storage.close();
        byte[] file = Files.readAllBytes(folder.resolve("pages.db"));
        assertEquals(2 * Storage.PAGE_SIZE, file.length);
        assertEquals(0, file[4095]);
        assertEquals(9, file[4096]);
    }

    @Test
    void refusesAFileThatEndsInsideAPage() throws IOException {
        Path cut = folder.resolve("cut.db");
        Files.write(cut, new byte[5000]);
        var error = assertThrows(IllegalStateException.class, () -> new FileStorage(cut));
        assertTrue(error.getMessage().contains("5000 bytes"), error.getMessage());
        Files.delete(cut); // Fails on Windows if the refused file was left open.
    }
}
