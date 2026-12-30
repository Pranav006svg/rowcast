package rowcast.query;

import java.util.List;
import rowcast.row.Value;
import rowcast.sql.SqlWriter;
import rowcast.trace.Trace;
import rowcast.trace.TraceEvent;

/**
 * One operator of a running query: a scan, a filter, a join, a sort. Each gives one row at a time
 * and gets its own rows from the steps below it by asking for them. So a query starts at the top,
 * and nothing is read before somebody wants it.
 */
abstract class Step {
    private final int number;
    private final Trace trace;
    private boolean ended;

    Step(String label, Plan plan, Step... below) {
        this.number = plan.add(label, below);
        this.trace = plan.trace();
    }

    /** The next row, or null if there is none. */
    final List<Value> next() {
        if (trace.on()) trace.emit(new TraceEvent.RowAsked(number));
        List<Value> row = ended ? null : produce();
        ended = row == null;
        if (trace.on()) {
            trace.emit(
                    ended
                            ? new TraceEvent.RowsEnded(number)
                            : new TraceEvent.RowGiven(number, written(row)));
        }
        return row;
    }

    /** Works out the next row. Not called again after it has returned null. */
    abstract List<Value> produce();

    /** Goes back to the first row. */
    final void restart() {
        begin();
        if (trace.on()) trace.emit(new TraceEvent.StepRestarted(number));
        rewind();
    }

    /** Allows more rows after the end. */
    final void begin() {
        ended = false;
    }

    /** Only steps that read a table are ever asked for this. */
    void rewind() {
        throw new IllegalStateException("this step cannot start again");
    }

    /**
     * Whether every condition is true for this row. Unknown is not enough. They are tried from left
     * to right, and the first that is not true decides, so later ones are not worked out.
     */
    final boolean passes(List<Condition> conditions, List<Value> row) {
        for (Condition condition : conditions) {
            Value answer = condition.formula().of(row);
            boolean yes = answer.equals(Values.TRUE);
            if (trace.on()) {
                String word = yes ? "TRUE" : answer.equals(Values.FALSE) ? "FALSE" : "UNKNOWN";
                trace.emit(new TraceEvent.ConditionTested(number, condition.text(), word));
            }
            if (!yes) return false;
        }
        return true;
    }

    static List<String> written(List<Value> values) {
        return values.stream().map(SqlWriter::write).toList();
    }

    int number() {
        return number;
    }

    Trace trace() {
        return trace;
    }
}
