package rowcast.sql;

import java.math.BigDecimal;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import rowcast.row.Value;
import rowcast.sql.Expression.Between;
import rowcast.sql.Expression.Binary;
import rowcast.sql.Expression.Call;
import rowcast.sql.Expression.Column;
import rowcast.sql.Expression.Function;
import rowcast.sql.Expression.In;
import rowcast.sql.Expression.IsNull;
import rowcast.sql.Expression.Literal;
import rowcast.sql.Expression.Negate;
import rowcast.sql.Expression.Not;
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
import rowcast.sql.Token.Kind;
import rowcast.trace.Trace;
import rowcast.trace.TraceEvent;

/**
 * Turns SQL text into a tree, or fails with an {@link SqlException} that points at the mistake. It
 * looks at one token at a time and never goes back, so the time grows only with the length.
 *
 * <p>There is one method for each kind of thing. For expressions they call each other in this
 * order, from the operators that hold together most loosely to the tightest:
 *
 * <pre>
 * or -> and -> not -> comparison -> sum -> product -> sign -> primary
 * </pre>
 *
 * <p>That is all there is to precedence. {@link #or} asks {@link #and} for each of its sides, so an
 * AND is complete before the OR gets it. Brackets start again at the top.
 */
public final class Parser {
    /**
     * How many brackets, NOTs and minus signs may stand inside each other. Each one makes the
     * methods below call each other once more, and Java's stack is limited.
     */
    static final int MAX_NESTING = 200;

    /**
     * How high the tree of an expression may be. A long a + b + c + ... needs no brackets, but its
     * tree is as high as it is long, and everything that walks through the tree later needs stack.
     * Java gives 1 MB by default. At 400, even comparing two trees fits into that; at 1,000 it did
     * not.
     */
    static final int MAX_HEIGHT = 400;

    // How error messages describe groups of tokens.
    private static final String OPERATOR = "an operator";
    private static final String COLUMN = "a column";
    private static final String VALUE = "a value";
    private static final String COMMA = "a comma";
    private static final String OPENING = "an opening bracket";
    private static final String CLOSING = "a closing bracket";
    private static final String TYPE = "a type (INTEGER, DECIMAL, TEXT, BOOLEAN or DATE)";
    private static final String END = "the end of the statement";

    private static final List<String> AFTER_TABLE =
            List.of("INNER", "LEFT", "JOIN", "ON", "WHERE", "GROUP", "HAVING", "ORDER", "LIMIT");

    private static final List<Operator> COMPARISONS =
            List.of(
                    Operator.EQUAL,
                    Operator.NOT_EQUAL,
                    Operator.LESS,
                    Operator.LESS_OR_EQUAL,
                    Operator.GREATER,
                    Operator.GREATER_OR_EQUAL);

    private final String sql;
    private final Tokenizer tokenizer;
    private final Trace trace;

    /** The next token. Everything before it has been used. */
    private Token token;

    private Token previous;

    /** The last short name of a table that was written without AS. It may be a misspelled word. */
    private Token shortName;

    /** What would have been right instead of the next token, and how to say it to a person. */
    private final Map<String, String> expected = new LinkedHashMap<>();

    /** Brackets that are not closed yet. The innermost is first. */
    private final Deque<Token> openBrackets = new ArrayDeque<>();

    private int nesting;

    private Parser(String sql, Trace trace) {
        this.sql = sql;
        this.tokenizer = new Tokenizer(sql);
        this.trace = trace;
        advance();
    }

    /** Reads exactly one statement. A semicolon at the end is allowed. */
    public static Statement parse(String sql) {
        return parse(sql, Trace.OFF);
    }

    public static Statement parse(String sql, Trace trace) {
        var parser = new Parser(sql, trace);
        Statement statement = parser.statement();
        parser.end();
        return statement;
    }

    // Statements

    private Statement statement() {
        int start = token.span().start();
        if (accept("CREATE")) return accept("TABLE") ? createTable(start) : createIndex(start);
        if (accept("INSERT")) return insert(start);
        if (accept("UPDATE")) return update(start);
        if (accept("DELETE")) return delete(start);
        require("SELECT");
        return select(start);
    }

    private void end() {
        boolean semicolon = accept(";", END);
        if (token.kind() == Kind.END) return;
        expected.put(END, END);
        throw semicolon ? unexpected("Rowcast runs one statement at a time.") : unexpected();
    }

    private Statement createTable(int start) {
        Name table = name("a name for the table");
        var columns = new ArrayList<NewColumn>();
        openBracket();
        do columns.add(newColumn());
        while (accept(",", COMMA));
        closeBracket();
        return node(new Statement.CreateTable(table, columns, spanFrom(start)));
    }

    private NewColumn newColumn() {
        if (token.is("PRIMARY")) {
            throw error("write PRIMARY KEY after the type of its column: id INTEGER PRIMARY KEY");
        }
        Name name = name("a name for a column");
        ColumnType type = type();
        boolean notNull = false;
        boolean primaryKey = false;
        while (true) { // In any order, and each at most once.
            if (!notNull && accept("NOT", "NOT NULL")) {
                require("NULL");
                notNull = true;
            } else if (!primaryKey && accept("PRIMARY", "PRIMARY KEY")) {
                require("KEY");
                primaryKey = true;
            } else {
                Span span = spanFrom(name.span().start());
                return node(new NewColumn(name, type, notNull, primaryKey, span));
            }
        }
    }

    private ColumnType type() {
        String word = token.kind() == Kind.NAME ? Tokenizer.capitals(token.value()) : "";
        if (word.equals("INT")) word = "INTEGER";
        if (word.equals("BOOL")) word = "BOOLEAN";
        for (ColumnType type : ColumnType.values()) {
            expected.put(type.name(), TYPE);
            if (!word.equals(type.name())) continue;
            advance();
            if (token.is("(")) throw error("types have no size here, so leave out the brackets");
            return type;
        }
        throw unexpected();
    }

    private Statement createIndex(int start) {
        require("INDEX");
        Name index = name("a name for the index");
        require("ON");
        Name table = name("the name of a table");
        openBracket();
        Name column = name("the name of a column");
        if (token.is(",")) throw error("an index has only one column in Rowcast");
        closeBracket();
        return node(new Statement.CreateIndex(index, table, column, spanFrom(start)));
    }

    private Statement insert(int start) {
        require("INTO");
        Name table = name("the name of a table");
        var columns = new ArrayList<Name>();
        if (token.is("(")) {
            openBracket();
            do columns.add(name("the name of a column"));
            while (accept(",", COMMA));
            closeBracket();
        } else {
            expected.put("(", OPENING);
        }
        require("VALUES");
        var rows = new ArrayList<NewRow>();
        do {
            int row = token.span().start();
            openBracket();
            var values = new ArrayList<Expression>();
            do values.add(expression());
            while (accept(",", COMMA));
            closeBracket();
            rows.add(node(new NewRow(values, spanFrom(row))));
        } while (accept(",", COMMA));
        return node(new Statement.Insert(table, columns, rows, spanFrom(start)));
    }

    private Statement update(int start) {
        Name table = name("the name of a table");
        require("SET");
        var assignments = new ArrayList<Assignment>();
        do {
            Name column = name("the name of a column");
            require("=");
            Expression value = expression();
            Span span = spanFrom(column.span().start());
            assignments.add(node(new Assignment(column, value, span)));
        } while (accept(",", COMMA));
        Where where = where();
        return node(new Statement.Update(table, assignments, where, spanFrom(start)));
    }

    private Statement delete(int start) {
        require("FROM");
        Name table = name("the name of a table");
        Where where = where();
        return node(new Statement.Delete(table, where, spanFrom(start)));
    }

    /** Null if there is none. */
    private Where where() {
        if (!accept("WHERE")) return null;
        int start = previous.span().start();
        return node(new Where(expression(), spanFrom(start)));
    }

    private Statement select(int start) {
        var items = new ArrayList<SelectItem>();
        do items.add(item());
        while (accept(",", COMMA));
        require("FROM");
        TableUse table = tableUse();
        List<Join> joins = joins();
        if (token.is(",")) {
            throw unexpected("To read several tables, write FROM a JOIN b ON a.id = b.id.");
        }

        Where where = where();
        var groups = new ArrayList<GroupKey>();
        if (accept("GROUP", "GROUP BY")) {
            require("BY");
            do groups.add(groupKey());
            while (accept(",", COMMA));
        }
        Having having = accept("HAVING") ? having() : null;
        var order = new ArrayList<SortKey>();
        if (accept("ORDER", "ORDER BY")) {
            require("BY");
            do order.add(sortKey());
            while (accept(",", COMMA));
        }
        Limit limit = accept("LIMIT") ? limit() : null;
        return node(
                new Statement.Select(
                        items, table, joins, where, groups, having, order, limit, spanFrom(start)));
    }

    /** A name for a column needs AS. Without it, a forgotten comma would look like a name. */
    private SelectItem item() {
        int start = token.span().start();
        if (accept("*")) return node(new AllColumns(null, previous.span()));
        if (token.kind() == Kind.NAME && tokenizer.followedBy(".*")) {
            Name table = silentName("the name of a table");
            require(".");
            require("*");
            return node(new AllColumns(table, spanFrom(start)));
        }
        Expression value = expression();
        if (!accept("AS")) return value;
        Name name = silentName("a name for the column");
        return node(new Named(value, name, spanFrom(start)));
    }

    /** students, students AS s, or students s. */
    private TableUse tableUse() {
        int start = token.span().start();
        Name table = silentName("the name of a table");
        Name name = null;
        if (accept("AS")) {
            name = silentName("a short name for the table");
        } else {
            refuseOtherJoins();
            if (token.kind() == Kind.NAME) {
                shortName = token;
                name = silentName("a short name for the table");
            }
        }
        refuseOtherJoins();
        return node(new TableUse(table, name, spanFrom(start)));
    }

    /**
     * Without this, RIGHT in "a RIGHT JOIN b" would be taken for a short name of a, and the query
     * would run as a normal join: a wrong answer without an error. MySQL does that with FULL.
     */
    private void refuseOtherJoins() {
        if (token.kind() != Kind.NAME || written(token).startsWith("\"")) return;
        String advice =
                switch (Tokenizer.capitals(token.value())) {
                    case "RIGHT" -> "no RIGHT JOIN. Swap the two tables and write LEFT JOIN";
                    case "FULL" -> "no FULL JOIN, only JOIN and LEFT JOIN";
                    case "CROSS" -> "no CROSS JOIN. Write JOIN and ON TRUE";
                    case "NATURAL" -> "no NATURAL JOIN. Write JOIN and say with ON what is equal";
                    case "USING" -> "no USING. Write ON a.id = b.id";
                    default -> null;
                };
        if (advice != null) throw error("Rowcast has " + advice);
    }

    private List<Join> joins() {
        var joins = new ArrayList<Join>();
        while (true) {
            int start = token.span().start();
            boolean left = accept("LEFT", "JOIN");
            if (left) accept("OUTER");
            if (left || accept("INNER", "JOIN")) require("JOIN");
            else if (!accept("JOIN")) return joins;
            TableUse table = tableUse();
            require("ON");
            joins.add(node(new Join(left, table, expression(), spanFrom(start))));
        }
    }

    private GroupKey groupKey() {
        int start = token.span().start();
        return node(new GroupKey(expression(), spanFrom(start)));
    }

    private Having having() {
        int start = previous.span().start();
        return node(new Having(expression(), spanFrom(start)));
    }

    private SortKey sortKey() {
        int start = token.span().start();
        Expression by = expression();
        boolean descending = !accept("ASC") && accept("DESC");
        return node(new SortKey(by, descending, spanFrom(start)));
    }

    private Limit limit() {
        int start = previous.span().start();
        if (token.kind() != Kind.NUMBER || token.value().contains(".")) {
            expected.put("a whole number", "a whole number");
            throw unexpected();
        }
        long rows = wholeNumber(token.value());
        advance();
        return node(new Limit(rows, spanFrom(start)));
    }

    // Expressions, from the loosest operator to the tightest

    /** An expression on its own, not a part of a larger one. */
    private Expression expression() {
        Expression whole = or();
        checkHeight(whole);
        return whole;
    }

    private Expression or() {
        int start = token.span().start();
        Expression left = and();
        while (accept("OR", OPERATOR)) left = binary(Operator.OR, left, and(), start);
        return left;
    }

    private Expression and() {
        int start = token.span().start();
        Expression left = not();
        while (accept("AND", OPERATOR)) left = binary(Operator.AND, left, not(), start);
        return left;
    }

    private Expression not() {
        int start = token.span().start();
        if (!accept("NOT", COLUMN)) return comparison();
        goDeeper();
        Expression operand = not();
        nesting--;
        return node(new Not(operand, spanFrom(start)));
    }

    /** At most one comparison: 1 &lt; x &lt; 5 would compare true or false with 5. */
    private Expression comparison() {
        int start = token.span().start();
        Expression left = sum();
        Expression comparison = comparisonAfter(left, start);
        if (comparison == null) return left;
        if (startsComparison()) {
            throw error("a comparison cannot follow another one. Use AND or brackets between them");
        }
        return comparison;
    }

    private Expression comparisonAfter(Expression left, int start) {
        for (Operator operator : COMPARISONS) {
            if (accept(operator.symbol, OPERATOR)) return binary(operator, left, sum(), start);
        }
        if (accept("IS", OPERATOR)) {
            boolean negated = accept("NOT");
            require("NULL");
            return node(new IsNull(left, negated, spanFrom(start)));
        }
        boolean negated = accept("NOT", OPERATOR);
        if (accept("BETWEEN", negated ? "BETWEEN" : OPERATOR)) {
            // The sides are sums, so they cannot swallow the AND that stands between them.
            Expression low = sum();
            require("AND");
            Expression high = sum();
            return node(new Between(left, low, high, negated, spanFrom(start)));
        }
        if (accept("IN", negated ? "IN" : OPERATOR)) {
            openBracket();
            goDeeper();
            var choices = new ArrayList<Expression>();
            do choices.add(or());
            while (accept(",", COMMA));
            nesting--;
            closeBracket();
            return node(new In(left, choices, negated, spanFrom(start)));
        }
        if (negated) throw unexpected();
        return null;
    }

    private boolean startsComparison() {
        for (Operator operator : COMPARISONS) if (token.is(operator.symbol)) return true;
        return token.is("IS") || token.is("IN") || token.is("BETWEEN") || token.is("NOT");
    }

    private Expression sum() {
        int start = token.span().start();
        Expression left = product();
        while (true) {
            if (accept("+", OPERATOR)) left = binary(Operator.ADD, left, product(), start);
            else if (accept("-", OPERATOR))
                left = binary(Operator.SUBTRACT, left, product(), start);
            else return left;
        }
    }

    private Expression product() {
        int start = token.span().start();
        Expression left = sign();
        while (true) {
            if (accept("*", OPERATOR)) left = binary(Operator.MULTIPLY, left, sign(), start);
            else if (accept("/", OPERATOR)) left = binary(Operator.DIVIDE, left, sign(), start);
            else if (accept("%", OPERATOR)) left = binary(Operator.REMAINDER, left, sign(), start);
            else return left;
        }
    }

    private Expression sign() {
        int start = token.span().start();
        if (!accept("-", COLUMN)) return primary();
        // Together, because the lowest whole number has no positive twin.
        if (token.kind() == Kind.NUMBER) return number("-", start);
        goDeeper();
        Expression operand = sign();
        nesting--;
        return node(new Negate(operand, spanFrom(start)));
    }

    /** What has no operator outside of brackets: a value, a column, or anything in brackets. */
    private Expression primary() {
        int start = token.span().start();
        if (token.is("(")) {
            openBracket();
            goDeeper();
            Expression inside = or();
            nesting--;
            closeBracket();
            return inside;
        }
        if (token.kind() == Kind.NUMBER) return number("", start);
        if (token.kind() == Kind.TEXT) return literal(new Value.Text(advance().value()), start);
        expected.put(COLUMN, COLUMN);
        if (accept("NULL", VALUE)) return literal(Value.NULL, start);
        if (accept("TRUE", VALUE)) return literal(new Value.Bool(true), start);
        if (accept("FALSE", VALUE)) return literal(new Value.Bool(false), start);
        if (token.kind() != Kind.NAME) throw unexpected();
        String name = advance().value();
        if (token.is("(")) return call(start);
        if (!token.is(".")) return node(new Column(null, name, spanFrom(start)));
        Name table = new Name(name, previous.span());
        advance();
        String column = nameToken("the name of a column").value();
        return node(new Column(table, column, spanFrom(start)));
    }

    /**
     * After the name of a function. The names are not keywords, so a column may be called count.
     */
    private Expression call(int start) {
        Function function = null;
        for (Function each : Function.values()) {
            if (each.name().equals(Tokenizer.capitals(previous.value()))) function = each;
        }
        if (function == null) {
            throw new SqlException(sql, previous.span(), noFunction(previous.value()));
        }
        openBracket();
        Expression argument = null;
        if (function != Function.COUNT || !accept("*")) {
            if (token.is("*"))
                throw error("only COUNT can take *. " + function + " needs a column");
            if (Tokenizer.capitals(token.value()).equals("DISTINCT")) {
                throw error("Rowcast has no DISTINCT yet");
            }
            goDeeper();
            argument = or();
            nesting--;
        }
        closeBracket();
        return node(new Call(function, argument, spanFrom(start)));
    }

    private static String noFunction(String name) {
        List<String> all = Arrays.stream(Function.values()).map(Function::name).toList();
        String meant = Spelling.closestName(name, all);
        return "there is no function "
                + name
                + (meant == null
                        ? ". Rowcast has " + String.join(", ", all)
                        : ". Did you mean " + meant + "?");
    }

    private Expression number(String sign, int start) {
        String digits = sign + token.value();
        Value value =
                digits.contains(".")
                        ? new Value.Decimal(new BigDecimal(digits))
                        : new Value.Int(wholeNumber(digits));
        advance();
        return literal(value, start);
    }

    private long wholeNumber(String digits) {
        try {
            return Long.parseLong(digits);
        } catch (NumberFormatException e) {
            throw error(
                    "whole numbers go from " + Long.MIN_VALUE + " to " + Long.MAX_VALUE + " only");
        }
    }

    // Making nodes

    private Expression binary(Operator operator, Expression left, Expression right, int start) {
        return node(new Binary(operator, left, right, spanFrom(start)));
    }

    private Expression literal(Value value, int start) {
        return node(new Literal(value, spanFrom(start)));
    }

    private <T extends SyntaxNode> T node(T node) {
        if (trace.on()) {
            Span span = node.span();
            trace.emit(new TraceEvent.SqlNode(Outline.label(node), span.start(), span.end()));
        }
        return node;
    }

    /** From here to the end of the last token that was used. */
    private Span spanFrom(int start) {
        return new Span(start, previous.span().end());
    }

    private void goDeeper() {
        if (++nesting <= MAX_NESTING) return;
        throw new SqlException(
                sql,
                previous.span(),
                "this is nested too deeply. At most "
                        + MAX_NESTING
                        + " brackets, NOTs and minus signs can stand inside each other");
    }

    /** With a list and not with recursion, which would need the stack that this protects. */
    private void checkHeight(Expression whole) {
        record Place(Expression expression, int depth) {}
        var waiting = new ArrayDeque<Place>();
        waiting.push(new Place(whole, 1));
        while (!waiting.isEmpty()) {
            Place place = waiting.pop();
            if (place.depth > MAX_HEIGHT) {
                String problem =
                        "this expression is too long. At most "
                                + (MAX_HEIGHT - 1)
                                + " operators can follow each other";
                throw new SqlException(sql, whole.span(), problem);
            }
            for (Expression child : place.expression.children()) {
                waiting.push(new Place(child, place.depth + 1));
            }
        }
    }

    // Reading tokens

    /** Uses the next token and returns it. */
    private Token advance() {
        previous = token;
        token = tokenizer.next();
        expected.clear();
        if (trace.on()) {
            Span span = token.span();
            trace.emit(
                    new TraceEvent.SqlToken(
                            token.kind().name(), token.value(), span.start(), span.end()));
        }
        return previous;
    }

    /** Uses the next token if it is this one. If not, remembers that it would have been right. */
    private boolean accept(String keywordOrSymbol, String description) {
        if (token.is(keywordOrSymbol)) {
            advance();
            return true;
        }
        expected.put(keywordOrSymbol, description);
        return false;
    }

    private boolean accept(String keywordOrSymbol) {
        return accept(keywordOrSymbol, keywordOrSymbol);
    }

    private void require(String keywordOrSymbol) {
        if (!accept(keywordOrSymbol)) throw unexpected();
    }

    private Name name(String description) {
        return node(silentName(description));
    }

    /** A name that is part of a larger node, so it has no event of its own. */
    private Name silentName(String description) {
        Token name = nameToken(description);
        return new Name(name.value(), name.span());
    }

    private Token nameToken(String description) {
        expected.put(description, description);
        if (token.kind() == Kind.KEYWORD) {
            String word = written(token);
            throw unexpected("To use it as a name, put it in double quotes: \"" + word + "\".");
        }
        if (token.kind() == Kind.TEXT) {
            throw unexpected("A name needs no quotes, or double ones.");
        }
        if (token.kind() != Kind.NAME) throw unexpected();
        return advance();
    }

    private void openBracket() {
        if (!accept("(", OPENING)) throw unexpected();
        openBrackets.push(previous);
    }

    private void closeBracket() {
        if (!accept(")", CLOSING)) throw unexpected();
        openBrackets.pop();
    }

    // Errors

    private SqlException error(String problem) {
        return new SqlException(sql, token.span(), problem);
    }

    private SqlException unexpected(String... advice) {
        if (token.is(")") && openBrackets.isEmpty()) {
            return error("this ) has no opening bracket");
        }
        if (shortName != null && previous == shortName) {
            // In FROM t WERE a = 1, only the word after WERE shows that something is wrong.
            String meant = Spelling.closest(shortName, sql, AFTER_TABLE);
            if (meant != null) {
                String name = written(shortName);
                return new SqlException(
                        sql,
                        shortName.span(),
                        name + " would be a short name for the table. Did you mean " + meant + "?");
            }
        }
        var problem = new StringBuilder();
        if (token.kind() == Kind.END) problem.append("the statement ends too early: ");
        problem.append("expected ").append(anyOf(List.copyOf(expected.values())));
        if (token.kind() != Kind.END) problem.append(", but found ").append(describe(token));
        problem.append(".");
        for (String sentence : advice) problem.append(" ").append(sentence);

        String meant = Spelling.closest(token, sql, expected.keySet());
        boolean insideText =
                previous != null
                        && previous.kind() == Kind.TEXT
                        && previous.span().end() == token.span().start()
                        && token.kind() != Kind.END;
        boolean bracketMissing =
                expected.containsKey(")")
                        && (token.kind() == Kind.END || token.is(";") || startsNextPart());
        if (meant != null) {
            problem.append(" Did you mean ").append(meant).append("?");
        } else if (insideText) {
            problem.append(" To write a ' inside a text, write it twice: 'it''s'.");
        } else if (bracketMissing) {
            String place = SqlException.place(sql, openBrackets.peek().span().start());
            problem.append(" The ( at ")
                    .append(place.toLowerCase(Locale.ROOT))
                    .append(" is not closed.");
        }
        return error(problem.toString());
    }

    /** Words that never stand inside brackets, so the bracket was meant to end before them. */
    private boolean startsNextPart() {
        return List.of(
                        "VALUES", "SET", "FROM", "JOIN", "LEFT", "INNER", "WHERE", "GROUP",
                        "HAVING", "ORDER", "LIMIT")
                .stream()
                .anyMatch(token::is);
    }

    private static String anyOf(List<String> descriptions) {
        List<String> all = descriptions.stream().distinct().toList();
        if (all.size() == 1) return all.getFirst();
        return String.join(", ", all.subList(0, all.size() - 1)) + " or " + all.getLast();
    }

    private String describe(Token token) {
        String written = written(token);
        if (written.length() > 30) {
            int end = Character.isLowSurrogate(written.charAt(30)) ? 29 : 30;
            written = written.substring(0, end) + "...";
        }
        return switch (token.kind()) {
            case KEYWORD -> "the keyword " + token.value();
            case TEXT -> "the text " + written;
            case NUMBER -> "the number " + written;
            case SYMBOL -> describeSymbol(written);
            default -> written;
        };
    }

    /** Small marks as words, because "found ,." is hard to read. */
    private static String describeSymbol(String symbol) {
        return switch (symbol) {
            case "," -> COMMA;
            case "(" -> OPENING;
            case ")" -> CLOSING;
            case "." -> "a full stop";
            case ";" -> "a semicolon";
            default -> symbol;
        };
    }

    private String written(Token token) {
        return sql.substring(token.span().start(), token.span().end());
    }
}
