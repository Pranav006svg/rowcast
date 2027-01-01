package rowcast.query;

import java.util.Arrays;
import rowcast.trace.Trace;
import rowcast.trace.TraceEvent;

/**
 * Numbers the steps of one query as they are made, from the bottom up, and reports them. A join has
 * two steps below it, so the steps form a tree and cannot count themselves.
 */
final class Plan {
    private final Trace trace;
    private int steps;

    Plan(Trace trace) {
        this.trace = trace;
    }

    Trace trace() {
        return trace;
    }

    int add(About about, Step... below) {
        if (trace.on()) {
            var numbers = Arrays.stream(below).map(Step::number).toList();
            trace.emit(
                    new TraceEvent.PlanStep(
                            steps,
                            numbers,
                            about.kind(),
                            about.table(),
                            about.tree(),
                            about.label(),
                            about.parts()));
        }
        return steps++;
    }
}
