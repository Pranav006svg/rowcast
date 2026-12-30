package rowcast.query;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.function.Supplier;

/**
 * Makes random tables and statements whose answers must be the same in SQLite. Where the two have
 * different rules on purpose, it stays away: decimals are quarters, which SQLite's binary fractions
 * hold exactly, and numbers are too small to overflow. {@link SqliteTest} lists these.
 */
final class RandomQueries {
    enum Kind {
        INTEGER("INT"),
        DECIMAL("REAL"),
        TEXT("TEXT"),
        BOOLEAN("INT"),
        DATE("TEXT");

        final String inSqlite;

        Kind(String inSqlite) {
            this.inSqlite = inSqlite;
        }
    }

    record Field(String name, Kind kind, boolean notNull) {}

    private static final String[] TEXTS = {
        "''", "'Chennai'", "'chennai'", "'Delhi'", "'it''s'", "'சென்னை'", "'🚆'", "'\uffee'", "'Z'"
    };

    /** A key gets values from here too, because the short list would run out. */
    private static final String[] ENDINGS = {"", "a", "b", "🚆", "é"};

    private final Random random;

    /** The first field is the primary key. */
    final List<Field> fields = new ArrayList<>();

    RandomQueries(Random random) {
        this.random = random;
        Kind key = random.nextInt(2) == 0 ? Kind.INTEGER : pick(Kind.values());
        fields.add(new Field("id", key == Kind.BOOLEAN ? Kind.INTEGER : key, true));
        int number = 0;
        for (Kind kind : Kind.values()) {
            for (int n = random.nextInt(1, 3); n > 0; n--) {
                fields.add(new Field("c" + number++, kind, random.nextInt(4) == 0));
            }
        }
    }

    /** Only for expressions, over these columns. */
    RandomQueries(Random random, List<Field> fields) {
        this.random = random;
        this.fields.addAll(fields);
    }

    private <T> T pick(T[] all) {
        return all[random.nextInt(all.length)];
    }

    private <T> T pick(List<T> all) {
        return all.get(random.nextInt(all.size()));
    }

    Field key() {
        return fields.getFirst();
    }

    // Tables and rows

    String createTable(boolean sqlite) {
        var columns = new ArrayList<String>();
        for (Field field : fields) {
            String type = sqlite ? field.kind.inSqlite : field.kind.name();
            // SQLite allows nulls in most primary keys. Written out, both refuse them.
            String rule = field.notNull && (sqlite || field != key()) ? " NOT NULL" : "";
            columns.add(field.name + " " + type + rule + (field == key() ? " PRIMARY KEY" : ""));
        }
        return "CREATE TABLE t (" + String.join(", ", columns) + ")" + (sqlite ? " STRICT" : "");
    }

    /** Some of the rows may break a rule, on purpose. */
    String insert(int rows) {
        var all = new ArrayList<String>();
        for (int i = 0; i < rows; i++) {
            var values = new ArrayList<String>();
            for (Field field : fields) values.add(newValue(field));
            all.add("(" + String.join(", ", values) + ")");
        }
        return "INSERT INTO t VALUES " + String.join(", ", all);
    }

    private String newValue(Field field) {
        boolean isNull = random.nextInt(field.notNull ? 60 : 5) == 0;
        if (isNull) return "NULL";
        if (field != key()) return constant(field.kind);
        return switch (field.kind) {
            case INTEGER -> "" + random.nextInt(-300, 300);
            case DECIMAL -> random.nextInt(-300, 300) + pick(new String[] {".25", ".5", ".00"});
            case TEXT -> {
                String text = pick(TEXTS);
                String start = text.substring(0, text.length() - 1);
                yield start + random.nextInt(40) + pick(ENDINGS) + "'";
            }
            default -> date();
        };
    }

    private String date() {
        return String.format(
                "'20%02d-%02d-%02d'",
                random.nextInt(10), random.nextInt(1, 13), random.nextInt(1, 29));
    }

    private String constant(Kind kind) {
        return switch (kind) {
            case INTEGER -> "" + random.nextInt(-9, 10);
            case DECIMAL -> random.nextInt(-9, 10) + pick(new String[] {".25", ".5", ".00", ".75"});
            case TEXT -> pick(TEXTS);
            case BOOLEAN -> random.nextBoolean() ? "TRUE" : "FALSE";
            case DATE -> String.format("'200%d-0%d-01'", random.nextInt(3), random.nextInt(1, 4));
        };
    }

    // Expressions, with brackets around each part. The parser has its own tests.

    String expression(Kind kind, int depth) {
        if (depth == 0 || random.nextInt(4) == 0) return simple(kind);
        return switch (kind) {
            case INTEGER ->
                    random.nextInt(8) == 0
                            ? "-(" + expression(kind, depth - 1) + ")"
                            : two(() -> expression(kind, depth - 1), "+", "-", "*", "/", "%");
            case DECIMAL ->
                    switch (random.nextInt(6)) {
                        case 0 -> "-(" + expression(kind, depth - 1) + ")";
                        // Only by powers of two, so that no digits are lost in SQLite.
                        case 1 -> "(" + expression(kind, depth - 1) + " / " + pick(POWERS) + ")";
                        case 2 ->
                                "("
                                        + expression(kind, depth - 1)
                                        + pick(new String[] {" + ", " - ", " * "})
                                        + expression(Kind.INTEGER, depth - 1)
                                        + ")";
                        default -> two(() -> expression(kind, depth - 1), "+", "-", "*");
                    };
            case BOOLEAN -> "(" + condition(depth - 1) + ")";
            default -> simple(kind);
        };
    }

    private static final String[] POWERS = {"2", "4", "0.5", "-2.0", "0"};

    private String simple(Kind kind) {
        if (random.nextInt(25) == 0) return "NULL";
        var columns = fields.stream().filter(field -> field.kind == kind).toList();
        if (columns.isEmpty() || random.nextInt(3) == 0) return constant(kind);
        return pick(columns).name;
    }

    private String two(Supplier<String> side, String... operators) {
        return "(" + side.get() + " " + pick(operators) + " " + side.get() + ")";
    }

    String condition(int depth) {
        Kind kind = pick(Kind.values());
        // An integer and a decimal can be compared with each other.
        Kind other = kind == Kind.INTEGER && random.nextInt(4) == 0 ? Kind.DECIMAL : kind;
        int below = Math.max(0, depth - 1);
        Supplier<String> value = () -> expression(kind, below);
        Supplier<String> second = () -> expression(other, below);
        String not = random.nextInt(3) == 0 ? "NOT " : "";
        String comparison = pick(new String[] {"=", "=", "<>", "<", "<=", ">", ">="});
        return switch (random.nextInt(depth == 0 ? 6 : 10)) {
            case 0 -> value.get() + " IS " + not + "NULL";
            case 1 -> value.get() + " " + not + "IN (" + second.get() + ", " + second.get() + ")";
            case 2 -> value.get() + " " + not + "BETWEEN " + second.get() + " AND " + second.get();
            case 3, 4, 5 -> value.get() + " " + comparison + " " + second.get();
            case 6 -> "NOT (" + condition(depth - 1) + ")";
            case 7 -> expression(Kind.BOOLEAN, depth - 1);
            default ->
                    "("
                            + condition(depth - 1)
                            + (random.nextBoolean() ? ") AND (" : ") OR (")
                            + condition(depth - 1)
                            + ")";
        };
    }

    /** Often has a column = value that an index can answer, at any place between the ANDs. */
    String where() {
        if (random.nextInt(8) == 0) return "";
        var parts = new ArrayList<String>();
        for (int n = random.nextInt(3); n > 0; n--) parts.add(condition(random.nextInt(4)));
        if (parts.isEmpty() || random.nextBoolean()) {
            Field field = pick(fields);
            String value = field == key() ? newValue(field) : constant(field.kind);
            if (random.nextInt(20) == 0) value = "NULL";
            boolean whole = field.kind == Kind.INTEGER && !value.equals("NULL");
            if (whole && random.nextInt(5) == 0) value += ".0";
            boolean turned = random.nextInt(4) == 0;
            String equal = turned ? value + " = " + field.name : field.name + " = " + value;
            parts.add(random.nextInt(parts.size() + 1), equal);
        }
        return " WHERE " + String.join(" AND ", parts.stream().map(this::bracket).toList());
    }

    private String bracket(String condition) {
        return condition.contains(" OR ") || condition.contains(" AND ") || random.nextBoolean()
                ? "(" + condition + ")"
                : condition;
    }

    // Statements

    /**
     * A SELECT. The first sortedBy columns of the result are what it is sorted by. Exact means that
     * no two rows are equal in them, so the whole order is known.
     */
    record Select(String sql, int sortedBy, boolean exact) {}

    Select select() {
        var items = new ArrayList<String>();
        var order = new ArrayList<String>();
        for (int n = random.nextInt(3); n > 0; n--) {
            Kind kind = pick(Kind.values());
            // SQLite and Rowcast treat a constant here differently, so take a column.
            var columns = fields.stream().filter(field -> field.kind == kind).toList();
            String by = pick(columns).name;
            if (kind == Kind.INTEGER) by = "(" + by + " * " + random.nextInt(-2, 3) + ")";
            items.add(by);
            order.add(by + pick(new String[] {"", " ASC", " DESC"}));
        }
        boolean exact = random.nextBoolean();
        if (exact) {
            items.add("id");
            order.add(items.size() + pick(new String[] {"", " DESC"}));
        }
        int sortedBy = items.size();
        for (int n = random.nextInt(1, 4); n > 0; n--) {
            items.add(random.nextInt(4) == 0 ? "*" : expression(pick(Kind.values()), 3));
        }
        String sql = "SELECT " + String.join(", ", items) + " FROM t" + where();
        if (!order.isEmpty()) sql += " ORDER BY " + String.join(", ", order);
        // Without a full order, which rows a LIMIT keeps is up to the database.
        if (exact && random.nextInt(3) == 0) sql += " LIMIT " + random.nextInt(12);
        return new Select(sql, sortedBy, exact);
    }

    String delete() {
        return "DELETE FROM t" + where();
    }

    /**
     * An UPDATE, for Rowcast and for SQLite. SQLite checks a primary key after every row, and
     * Rowcast after the last. So in SQLite a changed key first goes far away and comes back in a
     * second step, which fails only if the final table would be wrong.
     */
    record Update(String sql, String first, String second) {}

    Update update() {
        var chosen = new ArrayList<Field>();
        for (Field field : fields) if (random.nextInt(5) == 0) chosen.add(field);
        if (chosen.isEmpty()) chosen.add(pick(fields));
        var plain = new ArrayList<String>();
        var first = new ArrayList<String>();
        String second = null;
        for (Field field : chosen) {
            String value = random.nextInt(6) == 0 ? newValue(field) : expression(field.kind, 2);
            boolean moves = field == key() && field.kind == Kind.INTEGER;
            if (moves && random.nextBoolean()) value = "id + " + random.nextInt(-3, 4);
            plain.add(field.name + " = " + value);
            if (field != key()) {
                first.add(field.name + " = " + value);
                continue;
            }
            boolean number = field.kind == Kind.INTEGER || field.kind == Kind.DECIMAL;
            first.add("id = " + (number ? "(" + value + ") + 1048576" : "'~' || " + value));
            second =
                    number
                            ? "UPDATE t SET id = id - 1048576 WHERE id > 524288"
                            : "UPDATE t SET id = substr(id, 2) WHERE substr(id, 1, 1) = '~'";
        }
        String where = where();
        return new Update(
                "UPDATE t SET " + String.join(", ", plain) + where,
                "UPDATE t SET " + String.join(", ", first) + where,
                second);
    }
}
