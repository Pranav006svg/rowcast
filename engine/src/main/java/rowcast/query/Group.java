package rowcast.query;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import rowcast.row.Value;
import rowcast.sql.Span;
import rowcast.trace.TraceEvent;
import rowcast.trace.TraceEvent.PlanStep.Kind;

/**
 * Puts rows with the same keys into one group and gives one row for each group: first its keys,
 * then what the functions gave. It has to take all rows from below before it can give its first
 * one. It keeps the groups in memory, but not their rows.
 *
 * <p>Without keys there is exactly one group, also if there are no rows: the number of rows in an
 * empty table is 0, and that is an answer. With keys, a group exists only if a row is in it.
 */
final class Group extends Step {
    /** The keys as they will be shown, and one tally for each function. */
    private record Members(List<Value> keys, List<Tally> tallies) {}

    private final Step below;
    private final List<Formula> keys;
    private final List<Aggregate> aggregates;
    private List<List<Value>> results; // Null until the first row is asked for.
    private int at;

    Group(
            Step below,
            List<Formula> keys,
            List<String> names,
            List<Aggregate> aggregates,
            Collection<Span> written,
            Plan plan) {
        super(About.step(Kind.GROUP, label(names, aggregates), written), plan, below);
        this.below = below;
        this.keys = keys;
        this.aggregates = aggregates;
    }

    private static String label(List<String> names, List<Aggregate> aggregates) {
        String how =
                names.isEmpty() ? "all rows in one group" : "group by " + String.join(", ", names);
        if (aggregates.isEmpty()) return how;
        return how
                + " and work out "
                + aggregates.stream().map(Aggregate::text).collect(Collectors.joining(", "));
    }

    @Override
    List<Value> produce() {
        if (results == null) readAll();
        return at == results.size() ? null : results.get(at++);
    }

    private void readAll() {
        var groups = new LinkedHashMap<List<Value>, Members>(); // Keeps the order they came in.
        if (keys.isEmpty()) groups.put(List.of(), newGroup(List.of()));
        for (List<Value> row = below.next(); row != null; row = below.next()) add(row, groups);

        // Everything is worked out before the first group is given. So if a sum is too large, that
        // is found even if a LIMIT would stop before it, whatever order the groups came in.
        results = new ArrayList<>();
        for (Members group : groups.values()) results.add(new ArrayList<>(group.keys));
        for (int i = 0; i < aggregates.size(); i++) {
            int number = 0;
            for (Members group : groups.values()) {
                results.get(number++).add(group.tallies.get(i).result());
            }
        }
    }

    private void add(List<Value> row, Map<List<Value>, Members> groups) {
        var shown = new ArrayList<Value>(keys.size());
        for (Formula key : keys) shown.add(key.of(row));
        // Here null is like any other value: all rows without a city are one group.
        List<Value> same = shown.stream().map(Values::sameForEqual).toList();
        Members group = groups.get(same);
        boolean isNew = group == null;
        if (isNew) {
            group = newGroup(shown);
            groups.put(same, group);
        }
        for (int i = 0; i < shown.size(); i++) {
            group.keys.set(i, Values.shorter(group.keys.get(i), shown.get(i)));
        }
        for (int i = 0; i < aggregates.size(); i++) {
            Formula argument = aggregates.get(i).argument();
            if (argument == null) group.tallies.get(i).addRow();
            else group.tallies.get(i).add(argument.of(row));
        }
        if (trace().on()) {
            trace().emit(new TraceEvent.RowGrouped(number(), written(shown), isNew));
        }
    }

    private Members newGroup(List<Value> keys) {
        return new Members(new ArrayList<>(keys), aggregates.stream().map(Tally::new).toList());
    }
}
