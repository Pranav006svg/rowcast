package rowcast.query;

import rowcast.sql.Expression.Function;
import rowcast.sql.SyntaxNode.ColumnType;

/**
 * A function that makes one value out of all rows of a group, such as MAX(age). The argument is
 * null for COUNT(*). Text is how it was written.
 */
record Aggregate(Function function, Formula argument, Place place, String text) {
    /** Null if only NULL can come out. */
    ColumnType type() {
        return switch (function) {
            case COUNT -> ColumnType.INTEGER;
            case AVG -> argument.type() == null ? null : ColumnType.DECIMAL;
            case SUM, MIN, MAX -> argument.type();
        };
    }
}
