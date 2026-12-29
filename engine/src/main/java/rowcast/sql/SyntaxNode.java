package rowcast.sql;

import java.util.List;

/**
 * A part of the tree that the parser makes. It says only what was written: whether a table or a
 * column exists, and whether the types fit, is checked later. Every node knows its place in the
 * text, so that the later checks can point at it too.
 *
 * <p>Brackets do not become nodes. They have done their work when the tree has the right shape. A
 * node's span leaves out brackets around it and includes those inside it.
 */
public sealed interface SyntaxNode
        permits Statement,
                SyntaxNode.Name,
                SyntaxNode.SelectItem,
                SyntaxNode.NewColumn,
                SyntaxNode.NewRow,
                SyntaxNode.Assignment,
                SyntaxNode.Where,
                SyntaxNode.SortKey,
                SyntaxNode.Limit {
    Span span();

    /** The name of a table, an index or a column of a new table. Spelled as it was written. */
    record Name(String text, Span span) implements SyntaxNode {}

    /** The star in SELECT *. */
    record AllColumns(Span span) implements SelectItem {}

    /** What can stand between SELECT and FROM. */
    sealed interface SelectItem extends SyntaxNode permits AllColumns, Expression {}

    /** Not null is only true if it was written. A primary key does not allow nulls either way. */
    record NewColumn(Name name, ColumnType type, boolean notNull, boolean primaryKey, Span span)
            implements SyntaxNode {}

    /** The values for one new row, with their brackets. */
    record NewRow(List<Expression> values, Span span) implements SyntaxNode {}

    /** One column = value of an UPDATE. */
    record Assignment(Name column, Expression value, Span span) implements SyntaxNode {}

    record Where(Expression condition, Span span) implements SyntaxNode {}

    /** One key of an ORDER BY. */
    record SortKey(Expression by, boolean descending, Span span) implements SyntaxNode {}

    record Limit(long rows, Span span) implements SyntaxNode {}

    enum ColumnType {
        INTEGER,
        DECIMAL,
        TEXT,
        BOOLEAN,
        DATE
    }
}
