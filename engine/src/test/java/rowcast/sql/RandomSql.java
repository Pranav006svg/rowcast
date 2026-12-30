package rowcast.sql;

import java.lang.reflect.Method;
import java.lang.reflect.RecordComponent;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.function.Supplier;
import rowcast.row.Value;
import rowcast.sql.Expression.Operator;
import rowcast.sql.SyntaxNode.AllColumns;
import rowcast.sql.SyntaxNode.Assignment;
import rowcast.sql.SyntaxNode.ColumnType;
import rowcast.sql.SyntaxNode.GroupKey;
import rowcast.sql.SyntaxNode.Having;
import rowcast.sql.SyntaxNode.Join;
import rowcast.sql.SyntaxNode.Limit;
import rowcast.sql.SyntaxNode.Name;
import rowcast.sql.SyntaxNode.Named;
import rowcast.sql.SyntaxNode.NewColumn;
import rowcast.sql.SyntaxNode.NewRow;
import rowcast.sql.SyntaxNode.SelectItem;
import rowcast.sql.SyntaxNode.SortKey;
import rowcast.sql.SyntaxNode.TableUse;
import rowcast.sql.SyntaxNode.Where;

/**
 * Makes random trees, writes them in the longest and messiest way that is still right, and compares
 * trees without their places in the text.
 */
final class RandomSql {
    private static final Span NOWHERE = new Span(0, 0);
    private static final String[] NAMES = {
        "a",
        "age",
        "city",
        "students",
        "_x1",
        "Name",
        "பெயர்",
        "straße",
        "order",
        "my table",
        "1st",
        "say \"hi\"",
        "Select",
        "form",
        "date",
        "text",
        "a.b",
        "it's",
        "--",
        "🚆",
        "ſelect"
    };
    private static final String[] TEXTS = {
        "",
        "Chennai",
        "it's",
        "''",
        "\"",
        "SELECT",
        "-- no comment",
        "two\nlines",
        "சென்னை 🚆",
        "(",
        ";",
        "a\\'",
        "\t",
        "‘curly’"
    };

    private final Random random;

    RandomSql(Random random) {
        this.random = random;
    }

    // Random trees

    Statement statement() {
        return switch (random.nextInt(8)) {
            case 0 -> new Statement.CreateTable(name(), some(this::newColumn, 5), NOWHERE);
            case 1 -> new Statement.CreateIndex(name(), name(), name(), NOWHERE);
            case 2 -> {
                List<Name> columns = random.nextBoolean() ? List.of() : some(this::name, 4);
                yield new Statement.Insert(name(), columns, some(this::newRow, 4), NOWHERE);
            }
            case 3 -> new Statement.Update(name(), some(this::assignment, 3), where(), NOWHERE);
            case 4 -> new Statement.Delete(name(), where(), NOWHERE);
            default ->
                    new Statement.Select(
                            some(this::item, 4),
                            tableUse(),
                            random.nextInt(3) > 0 ? List.of() : some(this::join, 3),
                            where(),
                            random.nextInt(3) > 0 ? List.of() : some(this::groupKey, 3),
                            random.nextInt(4) > 0 ? null : new Having(expression(3), NOWHERE),
                            random.nextBoolean() ? List.of() : some(this::sortKey, 3),
                            random.nextBoolean() ? null : new Limit(random.nextInt(100), NOWHERE),
                            NOWHERE);
        };
    }

    private <T> List<T> some(Supplier<? extends T> maker, int most) {
        var all = new ArrayList<T>();
        for (int n = random.nextInt(1, most + 1); n > 0; n--) all.add(maker.get());
        return all;
    }

    private Name name() {
        return new Name(NAMES[random.nextInt(NAMES.length)], NOWHERE);
    }

    private NewColumn newColumn() {
        var types = ColumnType.values();
        var type = types[random.nextInt(types.length)];
        return new NewColumn(name(), type, random.nextBoolean(), random.nextBoolean(), NOWHERE);
    }

    private Assignment assignment() {
        return new Assignment(name(), expression(3), NOWHERE);
    }

    private Where where() {
        return random.nextInt(5) == 0 ? null : new Where(expression(5), NOWHERE);
    }

    private NewRow newRow() {
        return new NewRow(some(() -> expression(2), 4), NOWHERE);
    }

    private SelectItem item() {
        return switch (random.nextInt(8)) {
            case 0 -> new AllColumns(null, NOWHERE);
            case 1 -> new AllColumns(name(), NOWHERE);
            case 2 -> new Named(expression(3), name(), NOWHERE);
            default -> expression(3);
        };
    }

    private TableUse tableUse() {
        return new TableUse(name(), random.nextBoolean() ? name() : null, NOWHERE);
    }

    private Join join() {
        return new Join(random.nextBoolean(), tableUse(), expression(3), NOWHERE);
    }

    private GroupKey groupKey() {
        return new GroupKey(expression(2), NOWHERE);
    }

    private SortKey sortKey() {
        return new SortKey(expression(2), random.nextBoolean(), NOWHERE);
    }

    Expression expression(int depth) {
        if (depth == 0 || random.nextInt(6) == 0) {
            return random.nextInt(3) == 0
                    ? new Expression.Column(
                            random.nextInt(3) == 0 ? name() : null, name().text(), NOWHERE)
                    : new Expression.Literal(value(), NOWHERE);
        }
        Supplier<Expression> below = () -> expression(depth - 1);
        boolean negated = random.nextBoolean();
        return switch (random.nextInt(13)) {
            case 0 -> new Expression.Negate(below.get(), NOWHERE);
            case 1, 2 -> new Expression.Not(below.get(), NOWHERE);
            case 3 -> new Expression.IsNull(below.get(), negated, NOWHERE);
            case 4 -> new Expression.In(below.get(), some(below, 3), negated, NOWHERE);
            case 5 ->
                    new Expression.Between(below.get(), below.get(), below.get(), negated, NOWHERE);
            case 6 -> {
                var functions = Expression.Function.values();
                var function = functions[random.nextInt(functions.length)];
                boolean star = function == Expression.Function.COUNT && random.nextBoolean();
                yield new Expression.Call(function, star ? null : below.get(), NOWHERE);
            }
            default -> {
                var operators = Operator.values();
                var operator = operators[random.nextInt(operators.length)];
                yield new Expression.Binary(operator, below.get(), below.get(), NOWHERE);
            }
        };
    }

    private Value value() {
        return switch (random.nextInt(8)) {
            case 0 -> Value.NULL;
            case 1 -> new Value.Bool(random.nextBoolean());
            case 2 -> new Value.Text(TEXTS[random.nextInt(TEXTS.length)]);
            case 3 ->
                    new Value.Decimal(
                            BigDecimal.valueOf(
                                    random.nextInt(-9_999, 9_999), random.nextInt(1, 6)));
            case 4 -> new Value.Int(random.nextBoolean() ? Long.MIN_VALUE : Long.MAX_VALUE);
            default -> new Value.Int(random.nextInt(-20, 100));
        };
    }

    // The messy way

    /**
     * Brackets around every part of an expression, so it needs no rules about precedence. Random
     * spaces, comments and capitals between and inside the words.
     */
    String messy(Statement statement) {
        var words = new ArrayList<String>();
        switch (statement) {
            case Statement.CreateTable create -> {
                add(words, "CREATE", "TABLE", quoted(create.table()), "(");
                for (var column : create.columns()) {
                    add(words, quoted(column.name()), column.type().name());
                    // The other way round than the writer does it.
                    if (column.primaryKey()) add(words, "PRIMARY", "KEY");
                    if (column.notNull()) add(words, "NOT", "NULL");
                    words.add(",");
                }
                words.set(words.size() - 1, ")");
            }
            case Statement.CreateIndex create -> {
                add(words, "CREATE", "INDEX", quoted(create.index()), "ON", quoted(create.table()));
                add(words, "(", quoted(create.column()), ")");
            }
            case Statement.Insert insert -> {
                add(words, "INSERT", "INTO", quoted(insert.table()));
                if (!insert.columns().isEmpty()) {
                    words.add("(");
                    for (var column : insert.columns()) add(words, quoted(column), ",");
                    words.set(words.size() - 1, ")");
                }
                words.add("VALUES");
                for (var row : insert.rows()) {
                    words.add("(");
                    list(words, row.values());
                    add(words, ")", ",");
                }
                words.removeLast();
            }
            case Statement.Update update -> {
                add(words, "UPDATE", quoted(update.table()), "SET");
                for (var assignment : update.assignments()) {
                    add(words, quoted(assignment.column()), "=");
                    expression(words, assignment.value());
                    words.add(",");
                }
                words.removeLast();
                where(words, update.where());
            }
            case Statement.Delete delete -> {
                add(words, "DELETE", "FROM", quoted(delete.table()));
                where(words, delete.where());
            }
            case Statement.Select select -> {
                words.add("SELECT");
                for (var item : select.items()) {
                    switch (item) {
                        case Expression e -> expression(words, e);
                        case Named(var value, var name, var span) -> {
                            expression(words, value);
                            add(words, "AS", quoted(name));
                        }
                        case AllColumns(var table, var span) -> {
                            if (table != null) add(words, quoted(table), ".");
                            words.add("*");
                        }
                    }
                    words.add(",");
                }
                words.removeLast();
                words.add("FROM");
                table(words, select.table());
                for (var join : select.joins()) {
                    if (join.left()) words.add("LEFT");
                    else if (random.nextBoolean()) words.add("INNER");
                    if (join.left() && random.nextBoolean()) words.add("OUTER");
                    words.add("JOIN");
                    table(words, join.table());
                    words.add("ON");
                    expression(words, join.on());
                }
                where(words, select.where());
                if (!select.groups().isEmpty()) {
                    add(words, "GROUP", "BY");
                    list(words, select.groups().stream().map(GroupKey::by).toList());
                }
                if (select.having() != null) {
                    words.add("HAVING");
                    expression(words, select.having().condition());
                }
                if (!select.order().isEmpty()) add(words, "ORDER", "BY");
                for (var key : select.order()) {
                    expression(words, key.by());
                    if (key.descending()) words.add("DESC");
                    else if (random.nextBoolean()) words.add("ASC");
                    words.add(",");
                }
                if (!select.order().isEmpty()) words.removeLast();
                if (select.limit() != null) add(words, "LIMIT", "" + select.limit().rows());
            }
        }
        if (random.nextBoolean()) words.add(";");
        var text = new StringBuilder(space());
        for (String word : words) text.append(anyCapitals(word)).append(space());
        return text.toString();
    }

    private void table(List<String> words, TableUse use) {
        words.add(quoted(use.table()));
        if (use.shortName() == null) return;
        if (random.nextBoolean()) words.add("AS");
        words.add(quoted(use.shortName()));
    }

    private void where(List<String> words, Where where) {
        if (where == null) return;
        words.add("WHERE");
        expression(words, where.condition());
    }

    private static void add(List<String> words, String... more) {
        words.addAll(List.of(more));
    }

    private static String quoted(Name name) {
        return '"' + name.text().replace("\"", "\"\"") + '"';
    }

    private void list(List<String> words, List<Expression> expressions) {
        for (var expression : expressions) {
            expression(words, expression);
            words.add(",");
        }
        words.removeLast();
    }

    private void expression(List<String> words, Expression expression) {
        words.add("(");
        switch (expression) {
            case Expression.Literal literal -> words.add(SqlWriter.write(literal));
            case Expression.Column column -> {
                if (column.table() != null) add(words, quoted(column.table()), ".");
                words.add(quoted(new Name(column.name(), NOWHERE)));
            }
            case Expression.Negate negate -> {
                words.add("-");
                expression(words, negate.operand());
            }
            case Expression.Not not -> {
                words.add("NOT");
                expression(words, not.operand());
            }
            case Expression.Binary binary -> {
                expression(words, binary.left());
                words.add(binary.operator().symbol);
                expression(words, binary.right());
            }
            case Expression.IsNull isNull -> {
                expression(words, isNull.operand());
                words.add("IS");
                if (isNull.negated()) words.add("NOT");
                words.add("NULL");
            }
            case Expression.In in -> {
                expression(words, in.operand());
                if (in.negated()) words.add("NOT");
                add(words, "IN", "(");
                list(words, in.choices());
                words.add(")");
            }
            case Expression.Between between -> {
                expression(words, between.operand());
                if (between.negated()) words.add("NOT");
                words.add("BETWEEN");
                expression(words, between.low());
                words.add("AND");
                expression(words, between.high());
            }
            case Expression.Call(var function, var argument, var span) -> {
                String name = function.name();
                add(words, random.nextBoolean() ? name : name.toLowerCase(), "(");
                if (argument == null) words.add("*");
                else expression(words, argument);
                words.add(")");
            }
        }
        words.add(")");
    }

    private String space() {
        return switch (random.nextInt(8)) {
            case 0 -> "\n";
            case 1 -> "\r\n\t";
            case 2 -> " -- a comment with ' and (\n";
            case 3 -> "\u00a0";
            default -> " ";
        };
    }

    private String anyCapitals(String word) {
        if (!Tokenizer.KEYWORDS.contains(word)) return word;
        var out = new StringBuilder();
        for (char c : word.toCharArray()) {
            out.append(random.nextBoolean() ? c : Character.toLowerCase(c));
        }
        return out.toString();
    }

    // Comparing

    /**
     * The tree with all its contents but no places. Reads the records themselves, so a new field
     * cannot be forgotten here.
     */
    static String withoutPlaces(Object node) {
        var text = new StringBuilder();
        withoutPlaces(node, text);
        return text.toString();
    }

    /** The parts of each kind of node that are not places. Asking Java each time is slow. */
    private static final ClassValue<List<Method>> PARTS =
            new ClassValue<>() {
                @Override
                protected List<Method> computeValue(Class<?> type) {
                    return Arrays.stream(type.getRecordComponents())
                            .filter(part -> part.getType() != Span.class)
                            .map(RecordComponent::getAccessor)
                            .toList();
                }
            };

    /** Into one builder, because joining the texts of each level copies them again and again. */
    private static void withoutPlaces(Object node, StringBuilder text) {
        if (node instanceof List<?> list) {
            text.append('[');
            for (int i = 0; i < list.size(); i++) {
                if (i > 0) text.append(", ");
                withoutPlaces(list.get(i), text);
            }
            text.append(']');
        } else if (!(node instanceof Record) || node instanceof Value) {
            text.append(node);
        } else {
            text.append(node.getClass().getSimpleName()).append('(');
            for (Method part : PARTS.get(node.getClass())) {
                try {
                    withoutPlaces(part.invoke(node), text);
                } catch (ReflectiveOperationException e) {
                    throw new AssertionError(e);
                }
                text.append(' ');
            }
            text.append(')');
        }
    }
}
