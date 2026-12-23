package rowcast.disk;

import java.io.EOFException;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import rowcast.storage.Storage;

/**
 * Keeps pages in one real file: page N starts at byte N x 4096. This package is the only part of
 * the engine that touches files, so everything else also runs in a browser.
 */
public final class FileStorage implements Storage {
    private final Path path;
    private final FileChannel channel;
    private int pageCount;

    /** Opens the file, creating an empty one if there is none. */
    public FileStorage(Path path) {
        this.path = path;
        try {
            channel =
                    FileChannel.open(
                            path,
                            StandardOpenOption.CREATE,
                            StandardOpenOption.READ,
                            StandardOpenOption.WRITE);
            long size = channel.size();
            if (size % PAGE_SIZE != 0) {
                channel.close();
                throw new IllegalStateException(
                        path + " is " + size + " bytes, which is not a whole number of pages");
            }
            pageCount = Math.toIntExact(size / PAGE_SIZE);
        } catch (IOException e) {
            throw failed("open", e);
        }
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
        }
    }

    private void checkOpen() {
        if (!channel.isOpen()) throw new IllegalStateException("storage is closed");
    }

    private UncheckedIOException failed(String action, IOException cause) {
        return new UncheckedIOException("could not " + action + " " + path, cause);
    }
}
