package rowcast.storage;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import rowcast.trace.Trace;
import rowcast.trace.TraceEvent;

/**
 * Lets tables and indexes share one file. It hands out pages, takes them back, and keeps the ones
 * nobody uses in a list: page 0 points to the first free page and each free page to the next.
 *
 * <p>Every page names its type and its owner. An owner is known by one page that never changes: the
 * first page of a table, or the root of a tree. So a wrong page number is caught when the page is
 * asked for, and is not read as if it were something else.
 *
 * <p>Holds at most one page at a time, so it works with any pool.
 */
public final class PageSpace {
    private static final byte[] FORMAT =
            "Rowcast file format 1".getBytes(StandardCharsets.US_ASCII);

    private final BufferPool pool;
    private final Trace trace;

    /** Opens the file behind the pool, or sets it up if it has no pages yet. */
    public PageSpace(BufferPool pool, Trace trace) {
        this.pool = pool;
        this.trace = trace;
        if (pool.pageCount() == 0) {
            try (var file = pool.allocate()) {
                file.page().reuse(PageType.FILE, 0);
                file.page().insert(FORMAT);
                file.markDirty();
            }
            return;
        }
        try (var file = pool.pin(0)) {
            Page page = file.page();
            boolean known = page.type() == PageType.FILE && page.hasRow(0);
            byte[] format = new byte[known ? page.row(0).remaining() : 0];
            if (known) page.row(0).get(format);
            if (!Arrays.equals(format, FORMAT)) {
                throw new IllegalStateException(
                        "this file was not made by Rowcast, or by a version with another format");
            }
        }
    }

    /**
     * Finds a page for this owner, a free one if there is one, and returns its number. The page is
     * empty. Owner 0 means the page starts something new and owns itself.
     */
    public int take(PageType type, int owner) {
        int id = firstFree();
        boolean reused = id != 0;
        if (reused) {
            int next;
            try (var pinned = pin(id, PageType.FREE, 0)) {
                next = pinned.page().next();
            }
            setFirstFree(next);
        } else {
            try (var added = pool.allocate()) {
                id = added.page().number();
            }
        }
        int newOwner = owner == 0 ? id : owner;
        try (var pinned = pool.pin(id)) {
            pinned.page().reuse(type, newOwner);
            pinned.markDirty();
        }
        if (trace.on()) trace.emit(new TraceEvent.PageTaken(id, newOwner, reused));
        return id;
    }

    /** Takes a page back. Nothing may point to it any more: its rows are gone at once. */
    public void free(int id) {
        int next = firstFree();
        try (var pinned = pool.pin(id)) {
            PageType type = pinned.page().type();
            if (type != PageType.ROWS && type != PageType.TREE) {
                throw new IllegalStateException("page " + id + " is " + type + ", not in use");
            }
            pinned.page().reuse(PageType.FREE, 0);
            pinned.page().setNext(next);
            pinned.markDirty();
        }
        setFirstFree(id);
        if (trace.on()) trace.emit(new TraceEvent.PageFreed(id));
    }

    /** Pins a page and checks that it is what the caller thinks it is. */
    public PinnedPage pin(int id, PageType type, int owner) {
        PinnedPage pinned = pool.pin(id);
        Page page = pinned.page();
        if (page.type() == type && page.owner() == owner) return pinned;
        String found = page.type() + " owned by " + page.owner();
        pinned.close();
        throw new IllegalStateException(
                "expected page "
                        + id
                        + " to be "
                        + type
                        + " owned by "
                        + owner
                        + ", it is "
                        + found);
    }

    /** The first page of the list of tables, or 0 if there is none yet. */
    public int catalogPage() {
        try (var file = pin(0, PageType.FILE, 0)) {
            return file.page().link();
        }
    }

    public void setCatalogPage(int id) {
        try (var file = pin(0, PageType.FILE, 0)) {
            file.page().setLink(id);
            file.markDirty();
        }
    }

    private int firstFree() {
        try (var file = pin(0, PageType.FILE, 0)) {
            return file.page().next();
        }
    }

    private void setFirstFree(int id) {
        try (var file = pin(0, PageType.FILE, 0)) {
            file.page().setNext(id);
            file.markDirty();
        }
    }

    public List<Integer> freePages() {
        var free = new ArrayList<Integer>();
        int id = firstFree();
        while (id != 0) {
            // A list that runs in a circle would never end.
            if (free.size() >= pool.pageCount()) {
                throw new IllegalStateException("the list of free pages has no end");
            }
            free.add(id);
            try (var pinned = pin(id, PageType.FREE, 0)) {
                id = pinned.page().next();
            }
        }
        return free;
    }

    /** Who owns each page that a table or a tree uses. Reads the whole file. */
    public Map<Integer, Integer> owners() {
        var owners = new TreeMap<Integer, Integer>();
        for (int id = 0; id < pool.pageCount(); id++) {
            try (var pinned = pool.pin(id)) {
                PageType type = pinned.page().type();
                if (type == PageType.ROWS || type == PageType.TREE) {
                    owners.put(id, pinned.page().owner());
                }
            }
        }
        return owners;
    }

    /**
     * Fails unless every page of the file is used exactly once: by the file itself, by the list of
     * free pages, or by one of the owners, whose pages the caller lists. A page that is missing
     * here has leaked: it takes up space and nothing will ever use it.
     */
    public void checkEveryPageIsUsedOnce(List<Integer> pagesInUse) {
        var users = new int[pool.pageCount()];
        users[0]++;
        for (int id : freePages()) users[id]++;
        for (int id : pagesInUse) users[id]++;
        for (int id = 0; id < users.length; id++) {
            if (users[id] == 1) continue;
            String problem = users[id] == 0 ? " has leaked" : " is used " + users[id] + " times";
            throw new IllegalStateException("page " + id + problem);
        }
    }
}
