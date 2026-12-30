package rowcast.query;

import java.util.List;
import rowcast.row.Value;

/**
 * Reads the whole right table again for each row on the left and tries every pair. Works for any
 * condition and needs no memory, but 1,000 rows and 1,000 rows are a million pairs.
 */
final class NestedLoopJoin extends Join {
    private final Source right;
    private boolean started;

    NestedLoopJoin(Parts parts, Source right, Plan plan) {
        super(label("a nested loop", parts), parts, parts.on(), right, plan);
        this.right = right;
    }

    @Override
    void search(List<Value> leftRow) {
        if (started) right.restart();
        started = true;
    }

    @Override
    List<Value> candidate() {
        return right.next();
    }
}
