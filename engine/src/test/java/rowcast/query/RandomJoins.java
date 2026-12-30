package rowcast.query;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.stream.Collectors;
import rowcast.query.RandomQueries.Field;
import rowcast.query.RandomQueries.Kind;

/**
 * Makes three small random tables and queries that join and group them. The tables share column
 * names, their values come from a short list and many are null, so that rows often fit together and
 * often do not. Like {@link RandomQueries}, it stays away from known differences to SQLite.
 */
final class RandomJoins {
    private static final String[] TEXTS = {"''", "'Chennai'", "'chennai'", "'Delhi'", "'🚆'"};
    private static final String[] DECIMALS = {"0.00", "1.0", "1.00", "2.50", "2.5", "3.0", "-1.0"};
    private static final String[] COMPARISONS = {"=", "<>", "<", "<=", ">", ">="};

    /** A table and its columns. The first is the primary key. */
    record Table(String name, List<Field> fields) {}

    /**
     * Core is the part from FROM to WHERE, to ask how many rows the joins gave. The first sortedBy
     * columns of the result are what it is sorted by, and exact means that these are all of them.
     */
    record Query(
            String sql, String core, int tables, boolean grouped, int sortedBy, boolean exact) {}

    private final Random random;
    final List<Table> tables = new ArrayList<>();

    RandomJoins(Random random) {
        this.random = random;
        for (String name : List.of("a", "b", "c")) {
            var fields = new ArrayList<Field>();
            fields.add(new Field("id", Kind.INTEGER, true));
            fields.add(new Field("k", Kind.INTEGER, false));
            for (Kind kind : List.of(Kind.DECIMAL, Kind.TEXT, Kind.BOOLEAN, Kind.DATE)) {
                String column = kind.name().substring(0, 2).toLowerCase();
                if (random.nextInt(4) > 0) fields.add(new Field(column, kind, false));
            }
            fields.add(new Field(name + "x", Kind.INTEGER, false)); // Only here, so never unclear.
            tables.add(new Table(name, fields));
        }
    }

    private <T> T pick(List<T> all) {
        return all.get(random.nextInt(all.size()));
    }

    private String pick(String... all) {
        return all[random.nextInt(all.length)];
    }

    // Tables

    static String create(Table table, boolean sqlite) {
        return "CREATE TABLE "
                + table.name
                + table.fields.stream()
                        .map(f -> f.name() + " " + (sqlite ? f.kind().inSqlite : f.kind().name()))
                        .collect(Collectors.joining(", ", " (", ")"))
                        .replaceFirst(",", " PRIMARY KEY,")
                + (sqlite ? " STRICT" : "");
    }

    /** Null if the table stays empty. */
    String insert(Table table) {
        int rows = random.nextInt(12) == 0 ? 0 : random.nextInt(1, 23);
        if (rows == 0) return null;
        var ids = new ArrayList<Integer>();
        for (int i = 0; i < rows; i++) ids.add(i);
        java.util.Collections.shuffle(ids, random); // So the primary key is not the row's place.
        return "INSERT INTO "
                + table.name
                + " VALUES "
                + ids.stream()
                        .map(id ->
                                table.fields.stream()
                                        .map(f -> f.name().equals("id") ? "" + id : value(f.kind()))
                                        .collect(Collectors.joining(", ", "(", ")")))
                        .collect(Collectors.joining(", "));
    }

    private String value(Kind kind) {
        if (random.nextInt(6) == 0) return "NULL";
        return switch (kind) {
            case INTEGER -> "" + random.nextInt(-1, 6);
            case DECIMAL -> pick(DECIMALS);
            case TEXT -> pick(TEXTS);
            case BOOLEAN -> pick("TRUE", "FALSE");
            case DATE -> "'200" + random.nextInt(3) + "-01-01'";
        };
    }

    // Queries

    Query query() {
        int count = new int[] {1, 2, 2, 2, 3, 3}[random.nextInt(6)];
        var used = new ArrayList<Table>();
        for (int i = 0; i < count; i++) used.add(pick(tables));
        boolean twice = new HashSet<>(used).size() < count;
        boolean renamed = twice || random.nextBoolean();

        // The columns under the names that they have in this query. Often without their table.
        var fields = new ArrayList<List<Field>>();
        for (int i = 0; i < count; i++) {
            var own = new ArrayList<Field>();
            for (Field field : used.get(i).fields) {
                long tablesWithIt = used.stream().filter(t -> t.fields.contains(field)).count();
                boolean bare = tablesWithIt == 1 && random.nextBoolean();
                String table = renamed ? "s" + i : used.get(i).name;
                String name = bare ? field.name() : table + "." + field.name();
                own.add(new Field(name, field.kind(), field.notNull()));
            }
            fields.add(own);
        }
        var core = new StringBuilder(" FROM ").append(use(used.getFirst(), renamed, 0));
        var visible = new ArrayList<>(fields.getFirst());
        for (int i = 1; i < count; i++) {
            core.append(pick(" JOIN ", " INNER JOIN ", " LEFT JOIN ", " LEFT OUTER JOIN "));
            core.append(use(used.get(i), renamed, i)).append(" ON ");
            core.append(on(visible, fields.get(i)));
            visible.addAll(fields.get(i));
        }
        var make = new RandomQueries(random, visible);
        if (random.nextInt(5) < 2) core.append(" WHERE ").append(make.condition(random.nextInt(3)));
        return random.nextInt(9) < 4
                ? grouped(core.toString(), visible, count)
                : plain(core.toString(), visible, count, renamed ? "s0" : used.getFirst().name);
    }

    private String use(Table table, boolean renamed, int number) {
        return renamed ? table.name + pick(" ", " AS ") + "s" + number : table.name;
    }

    /** Mostly column = column, alone or among other conditions, in any order. */
    private String on(List<Field> before, List<Field> added) {
        var all = new ArrayList<>(before);
        all.addAll(added);
        var make = new RandomQueries(random, all);
        var parts = new ArrayList<String>();
        if (random.nextInt(6) > 0) {
            parts.add(pair(before, added, "="));
            if (random.nextInt(5) == 0) parts.add(pair(before, added, "="));
        } else {
            parts.add(random.nextInt(3) == 0 ? "TRUE" : pair(before, added, pick(COMPARISONS)));
        }
        if (random.nextInt(3) == 0) {
            parts.add(random.nextInt(parts.size() + 1), "(" + make.condition(1) + ")");
        }
        String on = String.join(" AND ", parts);
        return random.nextInt(10) == 0 ? on + " OR (" + make.condition(0) + ")" : on;
    }

    /** A column from each side. Integers and decimals may be compared with each other. */
    private String pair(List<Field> before, List<Field> added, String comparison) {
        while (true) {
            Field left = pick(before);
            Field right = pick(added);
            if (left.kind() == Kind.BOOLEAN && random.nextInt(4) > 0) continue; // Fits too often.
            boolean numbers = isNumber(left.kind()) && isNumber(right.kind());
            if (left.kind() != right.kind() && !numbers) continue;
            boolean turned = random.nextBoolean();
            return (turned ? right : left).name()
                    + (" " + comparison + " ")
                    + (turned ? left : right).name();
        }
    }

    private static boolean isNumber(Kind kind) {
        return kind == Kind.INTEGER || kind == Kind.DECIMAL;
    }

    private Query plain(String core, List<Field> fields, int tables, String firstTable) {
        var make = new RandomQueries(random, fields);
        var items = new ArrayList<String>();
        for (int n = random.nextInt(1, 5); n > 0; n--) {
            items.add(
                    random.nextInt(3) == 0
                            ? make.expression(pick(List.of(Kind.values())), 2)
                            : pick(fields).name());
        }
        int sortable = items.size();
        boolean star = random.nextInt(5) == 0;
        if (star) items.add(random.nextBoolean() ? "*" : firstTable + ".*");
        return finish(items, sortable, star, core, "", tables, false);
    }

    private Query grouped(String core, List<Field> fields, int tables) {
        var make = new RandomQueries(random, fields);
        var items = new ArrayList<String>();
        var keys = new ArrayList<String>();
        for (int n = random.nextInt(3); n > 0; n--) {
            Field field = pick(fields);
            String key = field.name();
            if (random.nextInt(4) == 0) key = "(" + key + " IS NULL)";
            else if (field.kind() == Kind.INTEGER && random.nextInt(3) == 0) key += " % 3";
            keys.add(key);
            // A key can be used inside of something larger.
            boolean sum = field.kind() == Kind.INTEGER && !key.startsWith("(");
            items.add(sum && random.nextInt(4) == 0 ? "(" + key + ") * 2 + 1" : key);
        }
        for (int n = random.nextInt(items.isEmpty() ? 1 : 0, 4); n > 0; n--) {
            String function = function(make);
            boolean number = function.startsWith("COUNT") || function.startsWith("SUM");
            boolean two = number && random.nextInt(4) == 0;
            items.add(two ? function + " + COUNT(*)" : function);
        }
        String groups = "";
        if (!keys.isEmpty()) {
            var written = new ArrayList<String>();
            for (int i = 0; i < keys.size(); i++) {
                boolean number = items.get(i).equals(keys.get(i)) && random.nextInt(4) == 0;
                written.add(number ? "" + (i + 1) : keys.get(i));
            }
            groups = " GROUP BY " + String.join(", ", written);
        }
        if (random.nextInt(4) == 0) {
            String having =
                    switch (random.nextInt(4)) {
                        case 0 -> "COUNT(*) > " + random.nextInt(4);
                        case 1 -> "MAX(" + pick(fields).name() + ") IS NOT NULL";
                        case 2 -> "SUM(" + make.expression(Kind.INTEGER, 1) + ") < 9";
                        default ->
                                "MIN("
                                        + make.expression(Kind.INTEGER, 1)
                                        + ") <= AVG("
                                        + key(fields)
                                        + ")";
                    };
            if (random.nextInt(3) == 0) having = "NOT (" + having + ") OR COUNT(*) = 2";
            // SQLite wants a GROUP BY or a function before it allows HAVING. There is one inside.
            groups += " HAVING " + having;
        }
        return finish(items, items.size(), false, core, groups, tables, true);
    }

    private static String key(List<Field> fields) {
        return fields.getFirst().name();
    }

    private String function(RandomQueries make) {
        Kind number = random.nextBoolean() ? Kind.INTEGER : Kind.DECIMAL;
        Kind any = pick(List.of(Kind.values()));
        return switch (random.nextInt(6)) {
            case 0 -> "COUNT(*)";
            case 1 -> "COUNT(" + make.expression(any, 1) + ")";
            case 2 -> "SUM(" + make.expression(number, 1) + ")";
            case 3 -> "AVG(" + make.expression(number, 1) + ")";
            case 4 -> "MIN(" + make.expression(any, 1) + ")";
            default -> "MAX(" + make.expression(any, 1) + ")";
        };
    }

    private Query finish(
            List<String> items,
            int sortable,
            boolean star,
            String core,
            String groups,
            int tables,
            boolean grouped) {
        int sortedBy = random.nextInt(3) == 0 ? 0 : sortable;
        boolean exact = sortedBy > 0 && !star;
        var order = new ArrayList<String>();
        var named = new ArrayList<>(items);
        for (int i = 0; i < sortable; i++) {
            boolean alias = random.nextInt(4) == 0;
            if (alias) named.set(i, items.get(i) + " AS n" + i);
            if (i < sortedBy) order.add((alias ? "n" + i : "" + (i + 1)) + pick("", " DESC"));
        }
        String sql = "SELECT " + String.join(", ", named) + core + groups;
        if (!order.isEmpty()) sql += " ORDER BY " + String.join(", ", order);
        // Rows that are equal in everything can be swapped, so the first ones are known.
        if (exact && random.nextInt(5) == 0) sql += " LIMIT " + random.nextInt(1, 9);
        return new Query(sql, core, tables, grouped, sortedBy, exact);
    }
}
