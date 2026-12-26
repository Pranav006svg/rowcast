package rowcast.storage;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import rowcast.trace.Trace;
import rowcast.trace.TraceEvent;
import rowcast.trace.TraceEvent.PoolWriteBack.Reason;

/**
 * Keeps a fixed number of pages in memory, so that pages in use are not read from storage again and
 * again. All other code gets its pages here.
 *
 * <p>A changed page stays in memory until it is evicted, flushed, or the pool is closed. There is
 * no log yet, so a crash before that loses the change, even if the caller was told it worked.
 */
public final class BufferPool implements AutoCloseable {
    private final Pager pager;
    private final Trace trace;
    private final List<Frame> frames = new ArrayList<>();
    private final ArrayDeque<Frame> empty = new ArrayDeque<>();
    private final Map<Integer, Frame> byPage = new HashMap<>();
    private final EvictionOrder order;
    private boolean closed;

    /** The pool takes over the storage and closes it, so changes cannot miss their last chance. */
    public BufferPool(Storage storage, int frameCount, Trace trace) {
        if (frameCount < 1) throw new IllegalArgumentException("a buffer pool needs a frame");
        this.pager = new Pager(storage, trace);
        this.trace = trace;
        this.order = new EvictionOrder(frameCount);
        for (int i = 0; i < frameCount; i++) frames.add(new Frame(i));
        empty.addAll(frames);
    }

    /** Pages in storage, whether or not they are in memory. */
    public int pageCount() {
        checkOpen();
        return pager.pageCount();
    }

    /** Brings a page into memory if it is not there, and keeps it there until it is released. */
    public PinnedPage pin(int pageId) {
        checkOpen();
        Frame frame = byPage.get(pageId);
        if (frame != null) {
            if (trace.on()) trace.emit(new TraceEvent.PoolHit(pageId, frame.number));
            order.usedAgain(frame);
            return new PinnedPage(frame);
        }
        if (pageId < 0 || pageId >= pager.pageCount()) {
            throw new IllegalArgumentException("no page " + pageId + ", have " + pager.pageCount());
        }
        frame = chooseFrame("page " + pageId);
        if (trace.on()) trace.emit(new TraceEvent.PoolMiss(pageId, frame.number));
        evict(frame);
        pager.read(pageId, frame.page);
        return admit(frame, pageId);
    }

    /**
     * Adds an empty page to storage and pins it. Tables and trees get theirs from {@link
     * PageSpace}, which looks for a free page first and records who owns it.
     */
    public PinnedPage allocate() {
        checkOpen();
        Frame frame = chooseFrame("a new page");
        evict(frame);
        int pageId = pager.pageCount();
        if (trace.on()) trace.emit(new TraceEvent.PoolNew(pageId, frame.number));
        pager.allocate(frame.page);
        return admit(frame, pageId);
    }

    private Frame chooseFrame(String wanted) {
        Frame frame = empty.isEmpty() ? order.next() : empty.getFirst();
        if (frame != null) return frame;
        throw new IllegalStateException(
                "all "
                        + frames.size()
                        + " pages in the buffer pool are in use (pages "
                        + pinnedPages()
                        + "), so "
                        + wanted
                        + " has nowhere to go; release one or use a larger pool");
    }

    /** Afterwards the frame is empty. If saving its page fails, the page stays where it is. */
    private void evict(Frame frame) {
        if (frame.pageId == Frame.EMPTY) return;
        if (frame.dirty) writeBack(frame, Reason.EVICTION);
        else checkUnchanged(frame);
        if (trace.on()) trace.emit(new TraceEvent.PoolEvict(frame.pageId, frame.number));
        order.removed(frame);
        byPage.remove(frame.pageId);
        frame.pageId = Frame.EMPTY;
        empty.addFirst(frame);
    }

    /** Only called once the page is really in the frame, so a failed read leaves it empty. */
    private PinnedPage admit(Frame frame, int pageId) {
        empty.remove(frame);
        frame.pageId = pageId;
        byPage.put(pageId, frame);
        order.loaded(frame);
        return new PinnedPage(frame);
    }

    /**
     * The only way a changed page gets from memory to storage. When there is a log, it must be
     * flushed here first, up to the page's log position.
     */
    private void writeBack(Frame frame, Reason reason) {
        if (trace.on()) {
            trace.emit(new TraceEvent.PoolWriteBack(frame.pageId, frame.number, reason));
        }
        pager.write(frame.page);
        frame.dirty = false;
    }

    /** A clean page still has the checksum it was read or written with, unless code changed it. */
    private static void checkUnchanged(Frame frame) {
        if (!frame.page.checksumMatches()) {
            throw new IllegalStateException(
                    "page " + frame.pageId + " was changed but not marked dirty");
        }
    }

    /**
     * Writes every changed page and waits until storage has them. For use between operations: a
     * pinned page may be half changed, so it is an error.
     */
    public void flush() {
        checkOpen();
        checkNothingPinned();
        writeBackAll(Reason.FLUSH);
        pager.flush();
    }

    /**
     * Writes every changed page, closes the storage, and then reports pages that nobody released.
     * Closing twice is harmless.
     */
    @Override
    public void close() {
        if (closed) return;
        closed = true;
        try (pager) {
            writeBackAll(Reason.CLOSE);
        }
        checkNothingPinned();
    }

    private void writeBackAll(Reason reason) {
        var used = new ArrayList<>(byPage.values());
        // In page order, because disks like that and so that every run does the same.
        used.sort(Comparator.comparingInt(frame -> frame.pageId));
        for (Frame frame : used) if (frame.dirty) writeBack(frame, reason);
        for (Frame frame : used) checkUnchanged(frame);
    }

    /** Pages someone is using right now. Between two operations this must be empty. */
    public List<Integer> pinnedPages() {
        var pinned = new ArrayList<Integer>();
        for (Frame frame : frames) if (frame.pins > 0) pinned.add(frame.pageId);
        return pinned;
    }

    private void checkNothingPinned() {
        List<Integer> pinned = pinnedPages();
        if (!pinned.isEmpty()) {
            throw new IllegalStateException("pages " + pinned + " are still pinned");
        }
    }

    private void checkOpen() {
        if (closed) throw new IllegalStateException("the buffer pool is closed");
    }
}
