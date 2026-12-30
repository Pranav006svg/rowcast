package rowcast.sql;

import java.util.List;
import java.util.stream.Collectors;
import rowcast.row.Value;
import rowcast.sql.Expression.Between;
import rowcast.sql.Expression.Binary;
import rowcast.sql.Expression.Call;
import rowcast.sql.Expression.Column;
import rowcast.sql.Expression.In;
import rowcast.sql.Expression.IsNull;
import rowcast.sql.Expression.Literal;
import rowcast.sql.Expression.Negate;
import rowcast.sql.Expression.Not;
import rowcast.sql.SyntaxNode.Name;
import rowcast.sql.SyntaxNode.SelectItem;

/**
 * Turns a tree back into SQL. The parser makes the same tree from it again. Brackets are written
 * only where the tree would change without them.
 */
public final class SqlWriter {
    // How tightly each kind of expression holds together. The parser has one method for each.
    private static final int OR = 1;
    private static final int AND = 2;
    private static final int NOT = 3;
    private static final int COMPARISON = 4;
    private static final int SUM = 5;
    private static final int PRODUCT = 6;
    private static final int SIGN = 7;
    private static final int PRIMARY = 8;

    private SqlWriter() {}

    public static String write(Statement statement) {
        return switch (statement) {
            case Statement.CreateTable create ->
                    "CREATE TABLE "
                            + name(create.table().text())
                            + create.columns().stream()
                                    .map(c -> name(c.name().text()) + " " + type(c))
                                    .collect(Collectors.joining(", ", " (", ")"));
            case Statement.CreateIndex create ->
                    "CREATE INDEX "
                            + name(create.index().text())
                            + " ON "
                            + name(create.table().text())
                            + (" (" + name(create.column().text()) + ")");
            case Statement.Insert insert ->
                    "INSERT INTO "
                            + name(insert.table().text())
                            + (insert.columns().isEmpty() ? "" : names(insert.columns()))
                            + " VALUES "
                            + insert.rows().stream()
                                    .map(SqlWriter::row)
                                    .collect(Collectors.joining(", "));
            case Statement.Update update ->
                    "UPDATE "
                            + name(update.table().text())
                            + update.assignments().stream()
                                    .map(a -> name(a.column().text()) + " = " + write(a.value()))
                                    .collect(Collectors.joining(", ", " SET ", ""))
                            + where(update.where());
            case Statement.Delete delete ->
                    "DELETE FROM " + name(delete.table().text()) + where(delete.where());
            case Statement.Select select -> select(select);
        };
    }

    /** A new column's type, and what else was said about it. */
    static String type(SyntaxNode.NewColumn column) {
        return column.type()
                + (column.notNull() ? " NOT NULL" : "")
                + (column.primaryKey() ? " PRIMARY KEY" : "");
    }

    private static String where(SyntaxNode.Where where) {
        return where == null ? "" : " WHERE " + write(where.condition());
    }

    private static String select(Statement.Select select) {
        var out = new StringBuilder("SELECT ");
        out.append(select.items().stream().map(SqlWriter::item).collect(Collectors.joining(", ")));
        out.append(" FROM ").append(table(select.table()));
        for (SyntaxNode.Join join : select.joins()) {
            out.append(join.left() ? " LEFT JOIN " : " JOIN ").append(table(join.table()));
            out.append(" ON ").append(write(join.on()));
        }
        out.append(where(select.where()));
        if (!select.groups().isEmpty()) {
            out.append(
                    select.groups().stream()
                            .map(key -> write(key.by()))
                            .collect(Collectors.joining(", ", " GROUP BY ", "")));
        }
        if (select.having() != null) {
            out.append(" HAVING ").append(write(select.having().condition()));
        }
        if (!select.order().isEmpty()) {
            out.append(
                    select.order().stream()
                            .map(key -> write(key.by()) + (key.descending() ? " DESC" : ""))
                            .collect(Collectors.joining(", ", " ORDER BY ", "")));
        }
        if (select.limit() != null) out.append(" LIMIT ").append(select.limit().rows());
        return out.toString();
    }

    private static String row(SyntaxNode.NewRow row) {
        var out = new StringBuilder();
        list(out, row.values());
        return out.toString();
    }

    private static String item(SelectItem item) {
        return switch (item) {
            case SyntaxNode.AllColumns all -> star(all);
            case SyntaxNode.Named named ->
                    write(named.value()) + " AS " + name(named.name().text());
            case Expression expression -> write(expression);
        };
    }

    static String star(SyntaxNode.AllColumns all) {
        return all.table() == null ? "*" : name(all.table().text()) + ".*";
    }

    static String table(SyntaxNode.TableUse use) {
        String table = name(use.table().text());
        return use.shortName() == null ? table : table + " AS " + name(use.shortName().text());
    }

    public static String write(Expression expression) {
        var out = new StringBuilder();
        append(out, expression, OR);
        return out.toString();
    }

    /**
     * With brackets, if the expression holds together less tightly than its place needs.
     *
     * <p>Everything goes into one builder. Joining texts with + at each level would copy them again
     * and again, and would need much more stack for a deep tree.
     */
    private static void append(StringBuilder out, Expression expression, int needed) {
        boolean brackets = level(expression) < needed;
        if (brackets) out.append('(');
        switch (expression) {
            case Literal literal -> out.append(write(literal.value()));
            case Column column -> {
                if (column.table() != null) out.append(name(column.table().text())).append('.');
                out.append(name(column.name()));
            }
            case Negate negate -> negate(out, negate.operand());
            case Not not -> append(out.append("NOT "), not.operand(), NOT);
            case Binary binary -> binary(out, binary, level(binary));
            case IsNull isNull -> {
                append(out, isNull.operand(), SUM);
                out.append(isNull.negated() ? " IS NOT NULL" : " IS NULL");
            }
            case In in -> {
                append(out, in.operand(), SUM);
                list(out.append(in.negated() ? " NOT IN " : " IN "), in.choices());
            }
            case Between between -> {
                append(out, between.operand(), SUM);
                out.append(between.negated() ? " NOT BETWEEN " : " BETWEEN ");
                append(out, between.low(), SUM);
                append(out.append(" AND "), between.high(), SUM);
            }
            case Call call -> {
                out.append(call.function());
                if (call.argument() == null) out.append("(*)");
                else list(out, List.of(call.argument()));
            }
        }
        if (brackets) out.append(')');
    }

    private static void negate(StringBuilder out, Expression operand) {
        out.append('-');
        int start = out.length();
        // -5 would be read as a number and not as minus of 5.
        boolean number = operand instanceof Literal && level(operand) == PRIMARY;
        append(out, operand, number ? PRIMARY + 1 : SIGN);
        if (out.charAt(start) == '-') out.insert(start, ' '); // Two together can start a comment.
    }

    private static void binary(StringBuilder out, Binary binary, int level) {
        // 9 - 5 - 2 is (9 - 5) - 2, so an equal level needs brackets only on the right.
        // Comparisons do not follow each other at all.
        append(out, binary.left(), level == COMPARISON ? SUM : level);
        out.append(' ').append(binary.operator().symbol).append(' ');
        append(out, binary.right(), level + 1);
    }

    private static void list(StringBuilder out, List<Expression> expressions) {
        out.append('(');
        for (int i = 0; i < expressions.size(); i++) {
            if (i > 0) out.append(", ");
            append(out, expressions.get(i), OR);
        }
        out.append(')');
    }

    private static int level(Expression expression) {
        return switch (expression) {
            case Literal(Value.Int(long number), Span span) when number < 0 -> SIGN;
            case Literal(Value.Decimal(var number), Span span) when number.signum() < 0 -> SIGN;
            case Literal literal -> PRIMARY;
            case Column column -> PRIMARY;
            case Negate negate -> SIGN;
            case Not not -> NOT;
            case IsNull isNull -> COMPARISON;
            case In in -> COMPARISON;
            case Between between -> COMPARISON;
            case Call call -> PRIMARY;
            case Binary binary ->
                    switch (binary.operator()) {
                        case OR -> OR;
                        case AND -> AND;
                        case ADD, SUBTRACT -> SUM;
                        case MULTIPLY, DIVIDE, REMAINDER -> PRODUCT;
                        default -> COMPARISON;
                    };
        };
    }

    private static String names(List<Name> names) {
        return names.stream()
                .map(name -> name(name.text()))
                .collect(Collectors.joining(", ", " (", ")"));
    }

    /** As it would be written in a statement. SQL writes a date as a text. */
    public static String write(Value value) {
        return switch (value) {
            case Value.Null none -> "NULL";
            case Value.Int(long number) -> Long.toString(number);
            case Value.Decimal(var number) -> number.toPlainString();
            case Value.Text(String text) -> "'" + text.replace("'", "''") + "'";
            case Value.Bool(boolean yes) -> yes ? "TRUE" : "FALSE";
            case Value.Date(var day) -> "'" + day + "'";
        };
    }

    /** With double quotes if the name needs them. */
    public static String name(String name) {
        return Tokenizer.isPlainName(name) ? name : '"' + name.replace("\"", "\"\"") + '"';
    }
}
