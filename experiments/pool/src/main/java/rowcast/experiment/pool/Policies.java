package rowcast.experiment.pool;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.IntFunction;

/**
 * Ways to choose which page leaves a full pool, as simulations that see only page numbers. The
 * engine keeps one of them; the others stay here so that the comparison can be repeated.
 */
final class Policies {
    private Policies() {}

    /** Answers one request: true if the page was already in the pool. */
    interface Policy {
        boolean request(int page);
    }

    static Map<String, IntFunction<Policy>> all() {
        var all = new LinkedHashMap<String, IntFunction<Policy>>();
        all.put("LRU", Lru::new);
        all.put("Clock", Clock::new);
        all.put("Split", frames -> new Split(frames, 1));
        return all;
    }

    /** The page nobody has asked for the longest time leaves. */
    static final class Lru implements Policy {
        private final int frames;
        private final LinkedHashSet<Integer> pages = new LinkedHashSet<>();

        Lru(int frames) {
            this.frames = frames;
        }

        @Override
        public boolean request(int page) {
            boolean hit = pages.remove(page);
            if (!hit && pages.size() == frames) removeFirst(pages);
            pages.add(page);
            return hit;
        }
    }

    /**
     * A cheaper guess at LRU. Each request sets a mark. A hand goes round the frames, clears marks,
     * and takes the first page that has none.
     */
    static final class Clock implements Policy {
        private final int[] pageIn;
        private final boolean[] marked;
        private final Map<Integer, Integer> frameOf = new HashMap<>();
        private int hand;

        Clock(int frames) {
            pageIn = new int[frames];
            marked = new boolean[frames];
            Arrays.fill(pageIn, -1);
        }

        @Override
        public boolean request(int page) {
            Integer frame = frameOf.get(page);
            if (frame != null) {
                marked[frame] = true;
                return true;
            }
            while (marked[hand]) {
                marked[hand] = false;
                hand = (hand + 1) % marked.length;
            }
            frameOf.remove(pageIn[hand]);
            frameOf.put(page, hand);
            pageIn[hand] = page;
            marked[hand] = true;
            hand = (hand + 1) % marked.length;
            return false;
        }
    }

    /**
     * Resists scans, with the idea in MySQL's buffer pool: a page that has just been read is on
     * trial. Pages leave from the trial list first, and only a page that is asked for again later
     * moves to the main list. MySQL measures "later" in milliseconds. This counts page loads, so
     * the same requests always give the same result.
     */
    static final class Split implements Policy {
        private final int frames;
        private final int mainFrames;
        private final int wait;
        private final LinkedHashSet<Integer> main = new LinkedHashSet<>();
        private final LinkedHashSet<Integer> trial = new LinkedHashSet<>();
        private final Map<Integer, Long> loadedAt = new HashMap<>();
        private long loads;

        /** A page must have seen this many later loads before a request moves it to main. */
        Split(int frames, int wait) {
            this.frames = frames;
            this.wait = wait;
            mainFrames = frames - Math.max(1, frames * 3 / 8); // MySQL's default is 37% on trial.
        }

        @Override
        public boolean request(int page) {
            if (main.remove(page)) {
                main.add(page);
                return true;
            }
            if (trial.contains(page)) {
                if (loads - loadedAt.get(page) >= wait) {
                    trial.remove(page);
                    main.add(page);
                    if (main.size() > mainFrames) trial.add(removeFirst(main));
                }
                return true;
            }
            if (main.size() + trial.size() == frames) {
                loadedAt.remove(removeFirst(trial.isEmpty() ? main : trial));
            }
            trial.add(page);
            loadedAt.put(page, ++loads);
            return false;
        }
    }

    /**
     * The fewest reads any policy could need: the page wanted furthest in the future leaves. It has
     * to know every request in advance, so it is a limit to compare with and not a choice.
     */
    static boolean[] best(int[] requests, int frames) {
        var next = new int[requests.length];
        var seen = new HashMap<Integer, Integer>();
        for (int i = requests.length - 1; i >= 0; i--) {
            // Pages never wanted again get different large numbers, so none replaces another.
            next[i] = seen.getOrDefault(requests[i], requests.length + i);
            seen.put(requests[i], i);
        }
        var hits = new boolean[requests.length];
        var byNextUse = new TreeMap<Integer, Integer>();
        for (int i = 0; i < requests.length; i++) {
            hits[i] = byNextUse.remove(i) != null;
            if (!hits[i] && byNextUse.size() == frames) byNextUse.pollLastEntry();
            byNextUse.put(next[i], requests[i]);
        }
        return hits;
    }

    private static int removeFirst(LinkedHashSet<Integer> pages) {
        Iterator<Integer> first = pages.iterator();
        int page = first.next();
        first.remove();
        return page;
    }
}
