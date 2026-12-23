package rowcast.storage;

import java.util.ArrayList;
import java.util.List;

/** Keeps pages in memory, for the browser version and for tests. Nothing survives a restart. */
public final class MemoryStorage implements Storage {
    private final List<byte[]> pages = new ArrayList<>();
    private boolean closed;

    @Override
    public int pageCount() {
        checkOpen();
        return pages.size();
    }

    @Override
    public int allocate() {
        checkOpen();
        pages.add(new byte[PAGE_SIZE]);
        return pages.size() - 1;
    }

    @Override
    public void read(int pageId, byte[] target) {
        checkOpen();
        Storage.check(pageId, pages.size(), target);
        System.arraycopy(pages.get(pageId), 0, target, 0, PAGE_SIZE);
    }

    @Override
    public void write(int pageId, byte[] source) {
        checkOpen();
        Storage.check(pageId, pages.size(), source);
        System.arraycopy(source, 0, pages.get(pageId), 0, PAGE_SIZE);
    }

    /** Memory has nowhere safer to put the bytes, so there is nothing to do. */
    @Override
    public void flush() {
        checkOpen();
    }

    @Override
    public void close() {
        closed = true;
        pages.clear();
    }

    private void checkOpen() {
        if (closed) throw new IllegalStateException("storage is closed");
    }
}
