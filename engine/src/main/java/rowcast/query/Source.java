package rowcast.query;

import rowcast.row.RowAddress;
import rowcast.trace.Trace;

/** A step that reads a table. It knows where its last row is, so that the row can be changed. */
abstract class Source extends Step {
    Source(String label, Trace trace) {
        super(null, label, trace);
    }

    abstract RowAddress address();
}
