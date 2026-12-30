package rowcast.query;

import java.util.List;
import rowcast.row.Value;

/** Lets a row through if every condition is true. */
final class Filter extends Step {
    private final Step below;
    private final List<Condition> conditions;

    /** What is "rows", or "groups" after GROUP BY. */
    Filter(Step below, String what, List<Condition> conditions, Plan plan) {
        super("keep " + what + " where " + Condition.write(conditions), plan, below);
        this.below = below;
        this.conditions = conditions;
    }

    @Override
    List<Value> produce() {
        List<Value> row;
        do row = below.next();
        while (row != null && !passes(conditions, row));
        return row;
    }
}
