package rowcast.query;

import java.util.List;
import rowcast.row.Value;
import rowcast.sql.SqlWriter;
import rowcast.trace.Trace;
import rowcast.trace.TraceEvent;

/**
 * One operator of a running query: a scan, a filter, a sort. Each gives one row at a time and gets
 * its own rows from the step below it by asking for them. So a query starts at the top, and nothing
 * is read before somebody wants it.
 */
abstract class Step {
    private final int number;
    private final Trace trace;
    private boolean ended;

    /** The lowest step has no step below: null. */
    Step(Step below, String label, Trace trace) {
        this.number = below == null ? 0 : below.number + 1;
        this.trace = trace;
        if (trace.on()) trace.emit(new TraceEvent.PlanStep(number, number - 1, label));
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
                            : new TraceEvent.RowGiven(
                                    number, row.stream().map(SqlWriter::write).toList()));
        }
        return row;
    }

    /** Works out the next row. Not called again after it has returned null. */
    abstract List<Value> produce();

    int number() {
        return number;
    }

    Trace trace() {
        return trace;
    }
}
