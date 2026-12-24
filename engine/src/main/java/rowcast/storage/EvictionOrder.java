package rowcast.storage;

import java.util.LinkedHashSet;

/**
 * Decides which page leaves a full pool. A page that has just been loaded is on trial, and pages on
 * trial leave first. One that is asked for again, after some other page was loaded, moves to the
 * main list. So a table scan, which wants each page only for a moment, pushes out other scanned
 * pages and not the popular ones.
 *
 * <p>The two lists come from MySQL's buffer pool, which waits for a time before it moves a page.
 * Counting loads needs no clock and gives the same result on every run. Chosen by measurement: see
 * bench/results/2026-12-24-eviction.md.
 */
final class EvictionOrder {
    // Both run from the page that was used longest ago to the one used last.
    private final LinkedHashSet<Frame> trial = new LinkedHashSet<>();
    private final LinkedHashSet<Frame> main = new LinkedHashSet<>();
    private final int mainSize;
    private long loads;

    EvictionOrder(int frames) {
        mainSize = frames - Math.max(1, frames * 3 / 8);
    }

    void loaded(Frame frame) {
        frame.loadedAt = ++loads;
        trial.add(frame);
    }

    void usedAgain(Frame frame) {
        if (main.remove(frame)) {
            main.add(frame);
            return;
        }
        // Nothing was loaded since, so this may be a scan asking once for each row in the page.
        if (frame.loadedAt == loads) return;
        trial.remove(frame);
        main.add(frame);
        if (main.size() > mainSize) {
            Frame oldest = main.iterator().next();
            main.remove(oldest);
            trial.add(oldest);
        }
    }

    /** The page to give up next, or null if every page is pinned. */
    Frame next() {
        for (Frame frame : trial) if (frame.pins == 0) return frame;
        for (Frame frame : main) if (frame.pins == 0) return frame;
        return null;
    }

    void removed(Frame frame) {
        if (!trial.remove(frame)) main.remove(frame);
    }
}
