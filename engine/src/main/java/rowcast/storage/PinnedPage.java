package rowcast.storage;

/**
 * A page that cannot leave the buffer pool until this is closed. Meant for try-with-resources,
 * which releases the page even when the code using it fails:
 *
 * <pre>
 * try (var pinned = pool.pin(5)) {
 *     pinned.page().insert(row);
 *     pinned.markDirty();
 * }
 * </pre>
 *
 * <p>Do not keep the page or a row's bytes after closing: the same memory may hold another page.
 */
public final class PinnedPage implements AutoCloseable {
    private final Frame frame;
    private final int pageId;
    private boolean released;

    PinnedPage(Frame frame) {
        this.frame = frame;
        this.pageId = frame.pageId;
        frame.pins++;
    }

    public Page page() {
        checkHeld();
        return frame.page;
    }

    /** Must be called after any change, or the pool would not know that the page needs saving. */
    public void markDirty() {
        checkHeld();
        frame.dirty = true;
    }

    /** Releases the page. Closing twice is harmless and counts once. */
    @Override
    public void close() {
        if (released) return;
        released = true;
        frame.pins--;
    }

    private void checkHeld() {
        if (released) throw new IllegalStateException("page " + pageId + " was already released");
    }
}
