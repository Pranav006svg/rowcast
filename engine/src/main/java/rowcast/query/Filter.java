package rowcast.query;

import java.util.List;
import rowcast.row.Value;
import rowcast.trace.TraceEvent.PlanStep.Kind;

/** Lets a row through if every condition is true. */
final class Filter extends Step {
    private final Step below;
    private final List<Condition> conditions;

    /** For WHERE, or for HAVING, which looks at groups. */
    Filter(Step below, Kind kind, List<Condition> conditions, Plan plan) {
        super(about(kind, conditions), plan, below);
        this.below = below;
        this.conditions = conditions;
    }

    private static About about(Kind kind, List<Condition> conditions) {
        String what = kind == Kind.HAVING ? "groups" : "rows";
        String label = "keep " + what + " where " + Condition.write(conditions);
        return About.step(kind, label, Condition.spans(conditions));
    }

    @Override
    List<Value> produce() {
        List<Value> row;
        do row = below.next();
        while (row != null && !passes(conditions, row));
        return row;
    }
}
