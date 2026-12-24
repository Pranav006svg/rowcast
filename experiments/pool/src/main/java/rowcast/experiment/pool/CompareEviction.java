package rowcast.experiment.pool;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.IntFunction;
import rowcast.experiment.pool.Policies.Policy;
import rowcast.experiment.pool.Policies.Split;
import rowcast.experiment.pool.Workloads.Kind;
import rowcast.experiment.pool.Workloads.Requests;
import rowcast.storage.BufferPool;
import rowcast.storage.MemoryStorage;
import rowcast.trace.Trace;
import rowcast.trace.TraceEvent;

/** Prints how many pages each policy reads from storage for the same requests. */
public final class CompareEviction {
    private static final int[] FRAMES = {10, 50, 100, 200, 400};

    // The waiting rule was chosen on its own seeds, so the main table does not flatter it.
    private static final long[] SEEDS = {1, 2, 3, 4, 5};
    private static final long[] TUNING_SEEDS = {101, 102, 103};

    private CompareEviction() {}

    public static void main(String[] args) {
        System.out.println("Page reads, median of seeds " + Arrays.toString(SEEDS));
        System.out.println("In brackets: lowest to highest, then hit rate of row lookups only");
        table(Policies.all(), SEEDS, true);

        System.out.println();
        System.out.println(
                "How long a page waits on trial, seeds " + Arrays.toString(TUNING_SEEDS));
        Map<String, IntFunction<Policy>> waits = new LinkedHashMap<>();
        waits.put("wait 0", frames -> new Split(frames, 0));
        waits.put("wait 1", frames -> new Split(frames, 1));
        waits.put("1/4 of trial", frames -> new Split(frames, Math.max(1, frames * 3 / 32)));
        waits.put("1/2 of trial", frames -> new Split(frames, Math.max(1, frames * 3 / 16)));
        table(waits, TUNING_SEEDS, false);

        System.out.println();
        checkEngine();
    }

    /** The engine has its own code for the chosen policy. It must behave like the simulation. */
    private static void checkEngine() {
        long compared = 0;
        for (Kind kind : Kind.values()) {
            Requests requests = Workloads.make(kind, SEEDS[0]);
            for (int frames : FRAMES) {
                boolean[] simulated = run(f -> new Split(f, 1), frames, requests);
                if (!Arrays.equals(simulated, runEngine(frames, requests))) {
                    throw new IllegalStateException(kind + ", " + frames + " frames: not the same");
                }
                compared += simulated.length;
            }
        }
        System.out.printf(
                "The engine's buffer pool gave the same hit or miss as Split for all %,d requests"
                        + " compared%n",
                compared);
    }

    private static boolean[] runEngine(int frames, Requests requests) {
        var storage = new MemoryStorage();
        var setup = new BufferPool(storage, 1, Trace.OFF);
        for (int i = 0; i < Workloads.PAGES; i++) setup.allocate().close();
        setup.flush();

        var hits = new boolean[requests.pages().length];
        var last = new TraceEvent[1];
        var trace =
                Trace.to(event -> {
                    if (event instanceof TraceEvent.PoolHit) last[0] = event;
                    if (event instanceof TraceEvent.PoolMiss) last[0] = event;
                });
        try (var pool = new BufferPool(storage, frames, trace)) {
            for (int i = 0; i < hits.length; i++) {
                pool.pin(requests.pages()[i]).close();
                hits[i] = last[0] instanceof TraceEvent.PoolHit;
            }
        }
        return hits;
    }

    private static void table(
            Map<String, IntFunction<Policy>> policies, long[] seeds, boolean withBest) {
        for (Kind kind : Kind.values()) {
            var requests = new Requests[seeds.length];
            for (int i = 0; i < seeds.length; i++) requests[i] = Workloads.make(kind, seeds[i]);
            System.out.printf("%n%s: %,d requests%n", kind.title, requests[0].pages().length);
            System.out.printf("%6s", "frames");
            for (String name : policies.keySet()) System.out.printf("  %-32s", name);
            System.out.println(withBest ? "  Best possible" : "");
            for (int frames : FRAMES) {
                System.out.printf("%6d", frames);
                for (var policy : policies.values()) {
                    System.out.printf("  %-32s", summary(requests, r -> run(policy, frames, r)));
                }
                System.out.println(
                        withBest
                                ? "  " + summary(requests, r -> Policies.best(r.pages(), frames))
                                : "");
            }
        }
    }

    private interface Run {
        boolean[] hits(Requests requests);
    }

    static boolean[] run(IntFunction<Policy> policy, int frames, Requests requests) {
        Policy pool = policy.apply(frames);
        var hits = new boolean[requests.pages().length];
        for (int i = 0; i < hits.length; i++) hits[i] = pool.request(requests.pages()[i]);
        return hits;
    }

    private static String summary(Requests[] all, Run run) {
        var reads = new int[all.length];
        long lookups = 0;
        long lookupHits = 0;
        // Only counts are reported, so running the seeds side by side cannot change the result.
        boolean[][] results =
                Arrays.stream(all).parallel().map(run::hits).toArray(boolean[][]::new);
        for (int n = 0; n < all.length; n++) {
            boolean[] hits = results[n];
            for (int i = 0; i < hits.length; i++) {
                if (!hits[i]) reads[n]++;
                if (all[n].scan()[i]) continue;
                lookups++;
                if (hits[i]) lookupHits++;
            }
        }
        Arrays.sort(reads);
        String text =
                String.format(
                        "%,d [%,d-%,d]",
                        reads[reads.length / 2], reads[0], reads[reads.length - 1]);
        if (lookups > 0) text += String.format(" %.1f%%", 100.0 * lookupHits / lookups);
        return text;
    }
}
