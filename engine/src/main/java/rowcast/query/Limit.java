package rowcast.query;

import java.util.List;
import rowcast.row.Value;
import rowcast.sql.Span;
import rowcast.trace.TraceEvent.PlanStep.Kind;

/** Stops after some rows. The steps below are not asked again, so they read no further. */
final class Limit extends Step {
    private final Step below;
    private long left;

    Limit(Step below, long rows, Span span, Plan plan) {
        super(
                About.step(
                        Kind.LIMIT,
                        "stop after " + rows + (rows == 1 ? " row" : " rows"),
                        List.of(span)),
                plan,
                below);
        this.below = below;
        this.left = rows;
    }

    @Override
    List<Value> produce() {
        return left-- > 0 ? below.next() : null;
    }
}
