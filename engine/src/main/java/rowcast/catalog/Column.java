package rowcast.catalog;

import rowcast.sql.SyntaxNode.ColumnType;

/** One column of a table. Its name is spelled as in CREATE TABLE. A primary key is never null. */
public record Column(String name, ColumnType type, boolean notNull, boolean primaryKey) {
    public Column {
        notNull |= primaryKey;
    }
}
