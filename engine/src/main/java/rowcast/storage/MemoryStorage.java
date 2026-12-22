package rowcast.storage;

import java.util.ArrayList;
import java.util.List;

/** Keeps pages in memory, for the browser version and for tests. Nothing survives a restart. */
public final class MemoryStorage implements Storage {
    private final List<byte[]> pages = new ArrayList<>();

    @Override
    public int pageCount() {
        return pages.size();
    }

    @Override
    public int allocate() {
        pages.add(new byte[PAGE_SIZE]);
        return pages.size() - 1;
    }

    @Override
    public void read(int pageId, byte[] target) {
        check(pageId, target);
        System.arraycopy(pages.get(pageId), 0, target, 0, PAGE_SIZE);
    }

    @Override
    public void write(int pageId, byte[] source) {
        check(pageId, source);
        System.arraycopy(source, 0, pages.get(pageId), 0, PAGE_SIZE);
    }

    private void check(int pageId, byte[] buffer) {
        if (pageId < 0 || pageId >= pages.size()) {
            throw new IllegalArgumentException("no page " + pageId + ", have " + pages.size());
        }
        if (buffer.length != PAGE_SIZE) {
            throw new IllegalArgumentException("page buffer is " + buffer.length + " bytes");
        }
    }
}
