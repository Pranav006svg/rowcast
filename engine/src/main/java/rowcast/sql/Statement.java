package rowcast.sql;

import java.util.List;

/** One whole SQL statement, as a tree. The span leaves out a semicolon at the end. */
public sealed interface Statement extends SyntaxNode {
    record CreateTable(Name table, List<NewColumn> columns, Span span) implements Statement {}

    record CreateIndex(Name index, Name table, Name column, Span span) implements Statement {}

    /** The list of columns is empty if none were named. Then the values are for all of them. */
    record Insert(Name table, List<Name> columns, List<NewRow> rows, Span span)
            implements Statement {}

    /** Where is null if it was not written. Then all rows change. */
    record Update(Name table, List<Assignment> assignments, Where where, Span span)
            implements Statement {}

    /** Where is null if it was not written. Then all rows go. */
    record Delete(Name table, Where where, Span span) implements Statement {}

    /** Where and limit are null, and joins and order are empty, if they were not written. */
    record Select(
            List<SelectItem> items,
            TableUse table,
            List<Join> joins,
            Where where,
            List<SortKey> order,
            Limit limit,
            Span span)
            implements Statement {}
}
