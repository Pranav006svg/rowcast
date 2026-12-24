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
    void refusesToOpenTheSameFileTwiceInOneProgram() throws IOException {
        storage.allocate();
        Path file = folder.resolve("pages.db");
        Path otherName = folder.resolve("nowhere/../pages.db");
        for (Path path : new Path[] {file, otherName}) {
            var error = assertThrows(IllegalStateException.class, () -> new FileStorage(path));
            assertTrue(error.getMessage().endsWith("is already open"), error.getMessage());
        }
        storage.write(0, pageOf(3)); // The first one is not disturbed.
        assertEquals(1, triesToOpen(file)); // Its lock still keeps other programs out.
        storage.close();
        storage = open();
        assertArrayEquals(pageOf(3), read(0));
    }

    @Test
    void refusesAFileThatAnotherProgramHasOpen() throws Exception {
        Path file = folder.resolve("shared.db");
        Process other = start(file, "hold");
        try {
            assertEquals("open", other.inputReader().readLine());
            var error = assertThrows(IllegalStateException.class, () -> new FileStorage(file));
            assertTrue(error.getMessage().endsWith("is already open"), error.getMessage());
        } finally {
            other.destroyForcibly().waitFor();
        }
        new FileStorage(file).close(); // A killed program does not leave the file locked.
        assertEquals(0, triesToOpen(file));
    }

    private static int triesToOpen(Path file) throws IOException {
        try {
            return start(file, "try").waitFor();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Process start(Path file, String what) throws IOException {
        return new ProcessBuilder(
                        Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                        "-cp",
                        System.getProperty("java.class.path"),
                        OtherProgram.class.getName(),
                        file.toString(),
                        what)
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start();
    }

    /** Runs in a second JVM. Ends with an error if the file cannot be opened. */
    static final class OtherProgram {
        public static void main(String[] args) throws Exception {
            var storage = new FileStorage(Path.of(args[0]));
            System.out.println("open");
            if (args[1].equals("hold")) Thread.sleep(60_000); // The test kills it long before.
            storage.close();
        }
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
