package rowcast.query;

import java.util.List;
import rowcast.row.Value;
import rowcast.sql.SyntaxNode.ColumnType;

/** What a statement gives back. */
public sealed interface Result {
    /** The answer to a SELECT. A type is null if its column can only hold NULL. */
    record Rows(List<String> columns, List<ColumnType> types, List<List<Value>> rows)
            implements Result {}

    /** How many rows were added, changed or deleted, with that word. */
    record Changed(String how, long rows) implements Result {}

    /** A table or an index was made. */
    record Created(String what) implements Result {}
}
