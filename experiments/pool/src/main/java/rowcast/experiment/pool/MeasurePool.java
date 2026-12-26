package rowcast.experiment.pool;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import rowcast.disk.FileStorage;
import rowcast.row.RowStore;
import rowcast.storage.BufferPool;
import rowcast.storage.PageSpace;
import rowcast.trace.Trace;

/** Runs the work in {@link PoolWork} on a real file through pools of several sizes. */
public final class MeasurePool {
    private static final int[] FRAMES = {10, 50, 100, 200, 1_100};
    private static final int RUNS = 5;

    private MeasurePool() {}

    public static void main(String[] args) throws IOException {
        Path file = Files.createTempFile("rowcast-pool", ".db");
        try {
            for (int frames : FRAMES) {
                List<List<PoolWork.Step>> runs = new ArrayList<>();
                int pages = 0;
                for (int i = 0; i < RUNS; i++) {
                    Files.delete(file);
                    var storage = new PoolWork.Counting(new FileStorage(file));
                    try (var pool = new BufferPool(storage, frames, Trace.OFF)) {
                        var rows = RowStore.create(new PageSpace(pool, Trace.OFF), Trace.OFF);
                        runs.add(PoolWork.run(storage, rows, pool::flush));
                        pages = pool.pageCount();
                    }
                }
                PoolWork.print("Pool of " + frames + " pages", pages, PoolWork.median(runs));
            }
        } finally {
            Files.deleteIfExists(file);
        }
    }
}
