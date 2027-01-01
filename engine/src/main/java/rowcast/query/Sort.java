package rowcast.query;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import rowcast.row.Value;
import rowcast.sql.Span;
import rowcast.trace.TraceEvent.PlanStep.Kind;

/**
 * Gives the rows in order. It is the only step that has to take all rows from below before it can
 * give its first one, because the last row it reads may belong at the top. It keeps them in memory.
 */
final class Sort extends Step {
    /** One part of an ORDER BY. */
    record Key(Formula by, boolean descending, String text, Span span) {}

    /** A row with the values it is sorted by, so that they are worked out only once. */
    private record Sorted(List<Value> by, List<Value> row) {}

    private final Step below;
    private final List<Key> keys;
    private List<Sorted> rows;
    private int at;

    Sort(Step below, List<Key> keys, Plan plan) {
        super(about(keys), plan, below);
        this.below = below;
        this.keys = keys;
    }

    private static About about(List<Key> keys) {
        String by =
                keys.stream()
                        .map(key -> key.text() + (key.descending() ? " DESC" : ""))
                        .collect(Collectors.joining(", "));
        return About.step(Kind.SORT, "sort by " + by, keys.stream().map(Key::span).toList());
    }

    @Override
    List<Value> produce() {
        if (rows == null) readAll();
        return at == rows.size() ? null : rows.get(at++).row();
    }

    private void readAll() {
        rows = new ArrayList<>();
        for (List<Value> row = below.next(); row != null; row = below.next()) {
            var by = new ArrayList<Value>();
            for (Key key : keys) by.add(key.by().of(row));
            rows.add(new Sorted(by, row));
        }
        rows.sort(this::compare); // Rows that are equal here keep their order.
    }

    /** The first key that differs decides. Nulls come first, or last if it is descending. */
    private int compare(Sorted a, Sorted b) {
        for (int i = 0; i < keys.size(); i++) {
            int order = Values.order(a.by().get(i), b.by().get(i));
            if (order != 0) return keys.get(i).descending() ? -order : order;
        }
        return 0;
    }
}
