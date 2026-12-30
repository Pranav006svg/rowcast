package rowcast.query;

import java.util.ArrayList;
import java.util.List;

/** The joins of one query, in the order they were written. Later the planner will choose one. */
final class Joins {
    private record Wanted(Scope.Use right, boolean keepsLeft, List<Condition> on) {}

    private final List<Wanted> joins = new ArrayList<>();

    void add(Scope.Use right, boolean keepsLeft, List<Condition> on) {
        joins.add(new Wanted(right, keepsLeft, on));
    }

    /** Makes the steps on top of the one that reads the first table. */
    Step over(Step first, Plan plan) {
        Step top = first;
        for (Wanted join : joins) {
            int width = join.right.table().columns().size();
            var parts = new Join.Parts(top, join.on, join.keepsLeft, width);
            top = new NestedLoopJoin(parts, new TableScan(join.right.table(), plan), plan);
        }
        return top;
    }
}
