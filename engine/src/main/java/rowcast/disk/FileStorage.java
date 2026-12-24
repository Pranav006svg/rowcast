package rowcast.disk;

import java.io.EOFException;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import rowcast.storage.Storage;

/**
 * Keeps pages in one real file: page N starts at byte N x 4096. This package is the only part of
 * the engine that touches files, so everything else also runs in a browser.
 */
public final class FileStorage implements Storage {
    // On Linux, closing any channel to a file drops every lock this program holds on it. So a
    // second
    // open in the same program must be refused before it gets a channel that it would then close.
    private static final Set<Path> OPEN = ConcurrentHashMap.newKeySet();

    private final Path path;
    private final Path realPath;
    private final FileChannel channel;
    private int pageCount;

    /**
     * Opens the file, creating an empty one if there is none, and locks it until it is closed. Two
     * programs with their own pages in memory would overwrite each other's changes. The operating
     * system drops the lock when a program ends, even if it was killed.
     */
    public FileStorage(Path path) {
        this.path = path;
        try {
            if (Files.notExists(path)) createEmpty(path);
            realPath = path.toRealPath();
            if (!OPEN.add(realPath)) throw alreadyOpen();
            try {
                channel = openLocked();
            } catch (IOException | RuntimeException e) {
                OPEN.remove(realPath);
                throw e;
            }
            pageCount = Math.toIntExact(channel.size() / PAGE_SIZE);
        } catch (IOException e) {
            throw failed("open", e);
        }
    }

    private static void createEmpty(Path path) throws IOException {
        try {
            Files.createFile(path);
        } catch (FileAlreadyExistsException e) {
            // Another program was quicker. The lock decides who may use it.
        }
    }

    private FileChannel openLocked() throws IOException {
        var opened = FileChannel.open(realPath, StandardOpenOption.READ, StandardOpenOption.WRITE);
        try {
            if (opened.tryLock() == null) throw alreadyOpen();
            long size = opened.size();
            if (size % PAGE_SIZE != 0) {
                throw new IllegalStateException(
                        path + " is " + size + " bytes, which is not a whole number of pages");
            }
            return opened;
        } catch (IOException | RuntimeException e) {
            opened.close();
            throw e;
        }
    }

    private IllegalStateException alreadyOpen() {
        return new IllegalStateException(path + " is already open");
    }

    @Override
    public int pageCount() {
        checkOpen();
        return pageCount;
    }

    @Override
    public int allocate() {
        checkOpen();
        writeAt(pageCount, new byte[PAGE_SIZE]);
        return pageCount++;
    }

    @Override
    public void read(int pageId, byte[] target) {
        checkOpen();
        Storage.check(pageId, pageCount, target);
        var buffer = ByteBuffer.wrap(target);
        long start = (long) pageId * PAGE_SIZE;
        try {
            // One call may return only part of a page, so keep going until it is full.
            while (buffer.hasRemaining()) {
                if (channel.read(buffer, start + buffer.position()) < 0) {
                    throw new EOFException("file ends inside page " + pageId);
                }
            }
        } catch (IOException e) {
            throw failed("read page " + pageId + " of", e);
        }
    }

    @Override
    public void write(int pageId, byte[] source) {
        checkOpen();
        Storage.check(pageId, pageCount, source);
        writeAt(pageId, source);
    }

    private void writeAt(int pageId, byte[] source) {
        var buffer = ByteBuffer.wrap(source);
        long start = (long) pageId * PAGE_SIZE;
        try {
            while (buffer.hasRemaining()) channel.write(buffer, start + buffer.position());
        } catch (IOException e) {
            throw failed("write page " + pageId + " of", e);
        }
    }

    /**
     * A write only hands bytes to the operating system, which may hold them in memory for a while.
     * This asks it to put them on the disk and waits for the answer.
     */
    @Override
    public void flush() {
        checkOpen();
        try {
            channel.force(true);
        } catch (IOException e) {
            throw failed("flush", e);
        }
    }

    @Override
    public void close() {
        if (!channel.isOpen()) return;
        try (channel) {
            channel.force(true);
        } catch (IOException e) {
            throw failed("close", e);
        } finally {
            OPEN.remove(realPath);
        }
    }

    private void checkOpen() {
        if (!channel.isOpen()) throw new IllegalStateException("storage is closed");
    }

    private UncheckedIOException failed(String action, IOException cause) {
        return new UncheckedIOException("could not " + action + " " + path, cause);
    }
}
