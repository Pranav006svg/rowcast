package rowcast.query;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import rowcast.row.Value;
import rowcast.trace.TraceEvent;

/**
 * Puts each row from the left side next to every row of a table on the right that fits. There are
 * several ways to find the rows that may fit, one in each subclass. What happens to them then is
 * the same for all and stands here: test the rest of ON, and for LEFT JOIN keep a left row that
 * found no partner, with nulls.
 */
abstract class Join extends Step {
    /** What every way to join needs. Width is the number of columns of the right table. */
    record Parts(Step left, List<Condition> on, boolean keepsLeft, int width) {}

    private final Step left;
    private final List<Condition> rest;
    private final boolean keepsLeft;
    private final List<Value> nulls;

    private List<Value> leftRow; // Null if the next one has to be asked for.
    private boolean matched;

    /** Rest is the part of ON that the candidates still have to pass. */
    Join(String label, Parts parts, List<Condition> rest, Step right, Plan plan) {
        super(label, plan, parts.left, right);
        this.left = parts.left;
        this.rest = rest;
        this.keepsLeft = parts.keepsLeft;
        this.nulls = Collections.nCopies(parts.width, Value.NULL);
    }

    /** Begins to look for rows that may fit this one. */
    abstract void search(List<Value> leftRow);

    /** The next row of the right table that may fit, or null if there is none. */
    abstract List<Value> candidate();

    static String label(String how, Parts parts) {
        return (parts.keepsLeft ? "left join" : "join")
                + " with "
                + how
                + " on "
                + Condition.write(parts.on);
    }

    @Override
    final List<Value> produce() {
        while (true) {
            if (leftRow == null) {
                leftRow = left.next();
                if (leftRow == null) return null;
                matched = false;
                search(leftRow);
            }
            for (List<Value> right = candidate(); right != null; right = candidate()) {
                List<Value> both = together(leftRow, right);
                if (!passes(rest, both)) continue;
                matched = true;
                return both;
            }
            List<Value> alone = leftRow;
            leftRow = null;
            if (matched) continue;
            if (trace().on()) trace().emit(new TraceEvent.JoinAlone(number(), keepsLeft));
            if (keepsLeft) return together(alone, nulls);
        }
    }

    private static List<Value> together(List<Value> left, List<Value> right) {
        var both = new ArrayList<Value>(left.size() + right.size());
        both.addAll(left);
        both.addAll(right);
        return both;
    }
}
