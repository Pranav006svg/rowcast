package rowcast.query;

import java.util.List;
import rowcast.row.Value;

/** Stops after some rows. The steps below are not asked again, so they read no further. */
final class Limit extends Step {
    private final Step below;
    private long left;

    Limit(Step below, long rows, Plan plan) {
        super("stop after " + rows + (rows == 1 ? " row" : " rows"), plan, below);
        this.below = below;
        this.left = rows;
    }

    @Override
    List<Value> produce() {
        return left-- > 0 ? below.next() : null;
    }
}
