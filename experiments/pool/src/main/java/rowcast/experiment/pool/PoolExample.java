package rowcast.experiment.pool;

import java.util.Arrays;
import rowcast.storage.BufferPool;
import rowcast.storage.MemoryStorage;
import rowcast.trace.Trace;
import rowcast.trace.TraceEvent;

/** Eight page requests on a pool of three frames, printed from the engine's own trace. */
public final class PoolExample {
    private static final int[] REQUESTS = {1, 2, 1, 3, 4, 5, 1, 2};
    private static final int CHANGED = 1; // The second request also changes its page.

    private static final Integer[] memory = new Integer[3];

    private PoolExample() {}

    public static void main(String[] args) {
        var storage = new MemoryStorage();
        var setup = new BufferPool(storage, 1, Trace.OFF);
        for (int i = 0; i < 6; i++) setup.allocate().close();
        setup.flush();

        // Setup stays open: closing it would also close the storage that this pool uses next.
        try (var pool = new BufferPool(storage, 3, Trace.to(PoolExample::show))) {
            for (int i = 0; i < REQUESTS.length; i++) {
                System.out.println("Request " + (i + 1) + ": page " + REQUESTS[i]);
                try (var pinned = pool.pin(REQUESTS[i])) {
                    if (i == CHANGED) {
                        pinned.page().insert(new byte[] {1});
                        pinned.markDirty();
                        System.out.println("    changed in memory");
                    }
                }
                System.out.println("    memory: " + Arrays.toString(memory));
            }
        }
    }

    private static void show(TraceEvent event) {
        if (event instanceof TraceEvent.PoolMiss miss) memory[miss.frame()] = miss.page();
        System.out.println("    " + event);
    }
}
