package rowcast.query;

import rowcast.sql.Span;
import rowcast.sql.SqlException;
import rowcast.sql.SyntaxNode;

/** A part of a statement's text, kept so that an error can point at it while the query runs. */
record Place(String sql, Span span) {
    static Place of(String sql, SyntaxNode node) {
        return new Place(sql, node.span());
    }

    SqlException error(String problem) {
        return new SqlException(sql, span, problem);
    }
}
