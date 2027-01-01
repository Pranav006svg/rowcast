package rowcast.query;

import java.util.ArrayList;
import java.util.List;
import rowcast.catalog.Index;
import rowcast.catalog.Table;
import rowcast.sql.Expression.Operator;
import rowcast.sql.Span;
import rowcast.trace.TraceEvent;

/**
 * The joins of one query, in the order they were written, and how each is done.
 *
 * <p>The rule is simple until there are costs: a hash join if ON has a column = column, and if not
 * a nested loop, because nothing else works then. An index join only runs when it is asked for. It
 * can be far better than a hash join, for a few rows on the left, and far worse, for many. Without
 * knowing how many there are, the hash join is the safer guess: it reads each table once.
 */
final class Joins {
    private record Wanted(Scope.Use right, boolean keepsLeft, List<Condition> on, Span span) {}

    /** A condition of ON that says left column = right column, both by their place in the row. */
    private record Equal(int condition, int left, int right) {}

    private final List<Wanted> joins = new ArrayList<>();
    private final JoinMethod asked; // Null if the rule decides.
    private final boolean useIndexes;

    Joins(JoinMethod asked, boolean useIndexes) {
        this.asked = asked;
        this.useIndexes = useIndexes;
    }

    void add(Scope.Use right, boolean keepsLeft, List<Condition> on, Span span) {
        joins.add(new Wanted(right, keepsLeft, on, span));
    }

    /** Makes the steps on top of the one that reads the first table. */
    Step over(Step first, Plan plan) {
        Step top = first;
        for (Wanted join : joins) top = join(top, join, plan);
        return top;
    }

    private Step join(Step left, Wanted join, Plan plan) {
        Table table = join.right.table();
        var parts = new Join.Parts(left, join.on, join.keepsLeft, join.right, join.span);
        List<Equal> equals = equals(join.on, join.right.first());
        Equal indexed = useIndexes ? indexed(equals, table) : null;

        String why = "ON has a column = column";
        JoinMethod method = equals.isEmpty() ? JoinMethod.NESTED_LOOP : JoinMethod.HASH;
        if (equals.isEmpty()) why = "ON has no column = column that could be looked up";
        if (asked == JoinMethod.INDEX && indexed == null) {
            why = "there is no index on " + table.name() + " that fits, and " + why;
        } else if (asked == JoinMethod.NESTED_LOOP
                || asked == JoinMethod.INDEX
                || (asked == JoinMethod.HASH && !equals.isEmpty())) {
            method = asked;
            why = "it was asked for";
        }

        Step step =
                switch (method) {
                    case NESTED_LOOP ->
                            new NestedLoopJoin(parts, new TableScan(join.right, plan), plan);
                    case HASH ->
                            new HashJoin(
                                    parts,
                                    without(join.on, equals),
                                    equals.stream().mapToInt(Equal::left).toArray(),
                                    equals.stream().mapToInt(Equal::right).toArray(),
                                    new TableScan(join.right, plan),
                                    plan);
                    case INDEX -> {
                        Index index = table.indexOn(indexed.right);
                        var source =
                                new IndexScan(
                                        join.right, index, join.on.get(indexed.condition), plan);
                        List<Condition> rest = without(join.on, List.of(indexed));
                        yield new IndexJoin(parts, rest, indexed.left, source, plan);
                    }
                };
        if (plan.trace().on()) {
            plan.trace().emit(new TraceEvent.JoinChosen(step.number(), method.words, why));
        }
        return step;
    }

    /**
     * The conditions that say column = column, with one side in the new table and the other before
     * it. Pairs that do not fit these are never looked at by a hash or index join.
     *
     * <p>So the search stops after a condition that can fail, as a + 1 can when a is too large. A
     * nested loop tries that condition before the ones behind it, and reports the error. If those
     * were used to skip pairs, the error could be gone, and the answer would depend on how the join
     * was done.
     */
    private static List<Equal> equals(List<Condition> on, int firstRight) {
        var equals = new ArrayList<Equal>();
        for (int i = 0; i < on.size(); i++) {
            Formula formula = on.get(i).formula();
            if (formula.canFail()) break;
            if (!(formula instanceof Formula.Compare(var operator, var a, var b))) continue;
            if (operator != Operator.EQUAL) continue;
            if (!(a instanceof Formula.Field(int x, var type))) continue;
            if (!(b instanceof Formula.Field(int y, var otherType))) continue;
            int left = Math.min(x, y);
            int right = Math.max(x, y);
            if (left >= firstRight || right < firstRight) continue; // Both in the same table.
            equals.add(new Equal(i, left, right - firstRight));
        }
        return equals;
    }

    /** One that an index can answer, best a primary key. Null if there is none. */
    private static Equal indexed(List<Equal> equals, Table table) {
        Equal best = null;
        for (Equal equal : equals) {
            Index index = table.indexOn(equal.right);
            if (index == null) continue;
            if (index.primaryKey()) return equal;
            if (best == null) best = equal;
        }
        return best;
    }

    private static List<Condition> without(List<Condition> on, List<Equal> used) {
        var rest = new ArrayList<Condition>();
        for (int i = 0; i < on.size(); i++) {
            int number = i;
            if (used.stream().noneMatch(equal -> equal.condition == number)) rest.add(on.get(i));
        }
        return rest;
    }
}
