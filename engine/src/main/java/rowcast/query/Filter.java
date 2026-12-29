package rowcast.query;

import java.util.List;
import java.util.stream.Collectors;
import rowcast.row.Value;
import rowcast.trace.Trace;
import rowcast.trace.TraceEvent;

/**
 * Lets a row through if every condition is true. Unknown is not enough. Conditions are tried from
 * left to right, and the first that is not true decides, so later ones are not worked out.
 */
final class Filter extends Step {
    private final Step below;
    private final List<Condition> conditions;

    Filter(Step below, List<Condition> conditions, Trace trace) {
        super(
                below,
                "keep rows where "
                        + conditions.stream()
                                .map(Condition::text)
                                .collect(Collectors.joining(" AND ")),
                trace);
        this.below = below;
        this.conditions = conditions;
    }

    @Override
    List<Value> produce() {
        List<Value> row;
        do row = below.next();
        while (row != null && !passes(row));
        return row;
    }

    private boolean passes(List<Value> row) {
        for (Condition condition : conditions) {
            Value answer = condition.formula().of(row);
            boolean yes = answer.equals(Values.TRUE);
            if (trace().on()) {
                String word = yes ? "TRUE" : answer.equals(Values.FALSE) ? "FALSE" : "UNKNOWN";
                trace().emit(new TraceEvent.ConditionTested(number(), condition.text(), word));
            }
            if (!yes) return false;
        }
        return true;
    }
}
