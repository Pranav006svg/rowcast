package rowcast.sql;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import rowcast.sql.SyntaxNode.AllColumns;
import rowcast.sql.SyntaxNode.Assignment;
import rowcast.sql.SyntaxNode.GroupKey;
import rowcast.sql.SyntaxNode.Having;
import rowcast.sql.SyntaxNode.Join;
import rowcast.sql.SyntaxNode.Limit;
import rowcast.sql.SyntaxNode.Name;
import rowcast.sql.SyntaxNode.Named;
import rowcast.sql.SyntaxNode.NewColumn;
import rowcast.sql.SyntaxNode.NewRow;
import rowcast.sql.SyntaxNode.SortKey;
import rowcast.sql.SyntaxNode.TableUse;
import rowcast.sql.SyntaxNode.Where;

/**
 * The tree as labels and children, for drawing. A program that draws it does not have to know every
 * kind of node.
 */
public record Outline(String label, Span span, List<Outline> children) {
    public static Outline of(SyntaxNode node) {
        // A loop, because a stream needs about ten times as much stack for each level.
        var children = new ArrayList<Outline>();
        for (SyntaxNode child : children(node)) children.add(of(child));
        return new Outline(label(node), node.span(), children);
    }

    /** What to write into a node. Its children are not part of it. */
    public static String label(SyntaxNode node) {
        return switch (node) {
            case Statement.CreateTable create -> "CREATE TABLE";
            case Statement.CreateIndex create -> "CREATE INDEX";
            case Statement.Insert insert -> "INSERT";
            case Statement.Update update -> "UPDATE";
            case Statement.Delete delete -> "DELETE";
            case Statement.Select select -> "SELECT";
            case Name name -> "name " + SqlWriter.name(name.text());
            case AllColumns all -> SqlWriter.star(all);
            case Named named -> "AS " + SqlWriter.name(named.name().text());
            case TableUse use -> "table " + SqlWriter.table(use);
            case Join join -> join.left() ? "LEFT JOIN" : "JOIN";
            case NewColumn column -> SqlWriter.type(column);
            case NewRow row -> "row";
            case Assignment assignment -> "SET";
            case Where where -> "WHERE";
            case GroupKey key -> "GROUP BY";
            case Having having -> "HAVING";
            case SortKey key -> key.descending() ? "ORDER BY, descending" : "ORDER BY";
            case Limit limit -> "LIMIT " + limit.rows();
            case Expression.Literal literal -> SqlWriter.write(literal);
            case Expression.Column column -> "column " + SqlWriter.write(column);
            case Expression.Negate negate -> "minus";
            case Expression.Not not -> "NOT";
            case Expression.Binary binary -> binary.operator().symbol;
            case Expression.IsNull isNull -> isNull.negated() ? "IS NOT NULL" : "IS NULL";
            case Expression.In in -> in.negated() ? "NOT IN" : "IN";
            case Expression.Between between -> between.negated() ? "NOT BETWEEN" : "BETWEEN";
            case Expression.Call call -> call.function() + (call.argument() == null ? "(*)" : "");
        };
    }

    private static List<? extends SyntaxNode> children(SyntaxNode node) {
        return switch (node) {
            case Statement.CreateTable create -> join(create.table(), create.columns());
            case Statement.CreateIndex create ->
                    List.of(create.index(), create.table(), create.column());
            case Statement.Insert insert -> {
                var all = join(insert.table(), insert.columns());
                all.addAll(insert.rows());
                yield all;
            }
            case Statement.Update update -> {
                var all = join(update.table(), update.assignments());
                if (update.where() != null) all.add(update.where());
                yield all;
            }
            case Statement.Delete delete ->
                    delete.where() == null
                            ? List.of(delete.table())
                            : List.of(delete.table(), delete.where());
            case Statement.Select select -> {
                var all = new ArrayList<SyntaxNode>(select.items());
                all.add(select.table());
                all.addAll(select.joins());
                if (select.where() != null) all.add(select.where());
                all.addAll(select.groups());
                if (select.having() != null) all.add(select.having());
                all.addAll(select.order());
                if (select.limit() != null) all.add(select.limit());
                yield all;
            }
            case NewColumn column -> List.of(column.name());
            case NewRow row -> row.values();
            case Assignment assignment -> List.of(assignment.column(), assignment.value());
            case Where where -> List.of(where.condition());
            case GroupKey key -> List.of(key.by());
            case Having having -> List.of(having.condition());
            case SortKey key -> List.of(key.by());
            case Expression expression -> expression.children();
            case Name name -> List.of();
            case AllColumns all -> List.of();
            case Named named -> List.of(named.value());
            case TableUse use -> List.of();
            case Join join -> List.of(join.table(), join.on());
            case Limit limit -> List.of();
        };
    }

    private static List<SyntaxNode> join(SyntaxNode first, List<? extends SyntaxNode> others) {
        var all = new ArrayList<SyntaxNode>(Arrays.asList(first));
        all.addAll(others);
        return all;
    }
}
