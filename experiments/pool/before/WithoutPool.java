package rowcast.experiment.pool;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import rowcast.disk.FileStorage;
import rowcast.row.RowStore;
import rowcast.storage.Pager;
import rowcast.trace.Trace;

/** Runs the work in PoolWork on the last engine without a buffer pool. See run.sh. */
public final class WithoutPool {
    public static void main(String[] args) throws IOException {
        Path file = Files.createTempFile("rowcast-no-pool", ".db");
        List<List<PoolWork.Step>> runs = new ArrayList<>();
        int pages = 0;
        for (int i = 0; i < 5; i++) {
            Files.delete(file);
            try (var storage = new PoolWork.Counting(new FileStorage(file))) {
                var rows = new RowStore(new Pager(storage, Trace.OFF), Trace.OFF);
                runs.add(PoolWork.run(storage, rows, storage::flush));
                pages = storage.pageCount();
            }
        }
        Files.delete(file);
        PoolWork.print("No pool", pages, PoolWork.median(runs));
    }
}
