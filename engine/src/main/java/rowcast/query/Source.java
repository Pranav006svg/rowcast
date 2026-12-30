package rowcast.query;

import rowcast.row.RowAddress;

/** A step that reads a table. It knows where its last row is, so that the row can be changed. */
abstract class Source extends Step {
    Source(String label, Plan plan) {
        super(label, plan);
    }

    abstract RowAddress address();
}
