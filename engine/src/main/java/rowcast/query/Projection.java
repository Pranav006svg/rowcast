package rowcast.query;

import java.util.ArrayList;
import java.util.List;
import rowcast.row.Value;
import rowcast.sql.Span;
import rowcast.trace.TraceEvent.PlanStep.Kind;

/** Makes the row that was asked for between SELECT and FROM: some columns, or sums with them. */
final class Projection extends Step {
    private final Step below;
    private final List<Formula> outputs;

    Projection(
            Step below, List<Formula> outputs, List<String> names, List<Span> written, Plan plan) {
        super(
                About.step(Kind.COLUMNS, "work out " + String.join(", ", names), written),
                plan,
                below);
        this.below = below;
        this.outputs = outputs;
    }

    @Override
    List<Value> produce() {
        List<Value> row = below.next();
        if (row == null) return null;
        var result = new ArrayList<Value>(outputs.size());
        for (Formula output : outputs) result.add(output.of(row));
        return result;
    }
}
