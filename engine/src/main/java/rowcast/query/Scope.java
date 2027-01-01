package rowcast.query;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import rowcast.catalog.Column;
import rowcast.catalog.Table;
import rowcast.sql.Expression;
import rowcast.sql.Span;
import rowcast.sql.Spelling;
import rowcast.sql.SqlException;
import rowcast.sql.SqlWriter;
import rowcast.sql.SyntaxNode.Name;
import rowcast.sql.SyntaxNode.TableUse;
import rowcast.sql.Tokenizer;

/**
 * The tables of a query and the names they have in it. A joined row holds the values of its tables
 * side by side, so finding a column means finding its place in that row.
 */
final class Scope {
    /** MySQL allows 61. Each join also makes the steps call each other a little deeper. */
    static final int MAX_TABLES = 60;

    /** A table, its name in this query, where its columns start in a joined row, and its place. */
    record Use(String name, Table table, int first, Span span) {}

    private final String sql;
    private final List<Use> uses;
    private final List<Use> later; // Joined after the place that this scope is for.

    private Scope(String sql, List<Use> uses, List<Use> later) {
        this.sql = sql;
        this.uses = uses;
        this.later = later;
    }

    static Scope of(String sql, Table table, Name written) {
        var use = new Use(table.name(), table, 0, written.span());
        return new Scope(sql, List.of(use), List.of());
    }

    static Scope of(String sql, List<TableUse> written, Function<Name, Table> tables) {
        var uses = new ArrayList<Use>();
        int first = 0;
        for (TableUse use : written) {
            Table table = tables.apply(use.table());
            String name = use.shortName() == null ? table.name() : use.shortName().text();
            if (uses.size() == MAX_TABLES) {
                throw new SqlException(
                        sql, use.span(), "a query can join at most " + MAX_TABLES + " tables");
            }
            if (named(uses, name) != null) {
                throw new SqlException(
                        sql,
                        use.span(),
                        "there are two tables called "
                                + name
                                + " in this query. Give one a short name: "
                                + SqlWriter.name(table.name())
                                + " AS other");
            }
            uses.add(new Use(name, table, first, use.span()));
            first += table.columns().size();
        }
        return new Scope(sql, uses, List.of());
    }

    /** What an ON can see: the tables before its join and the one that it joins. */
    Scope upTo(int tables) {
        return new Scope(sql, uses.subList(0, tables), uses.subList(tables, uses.size()));
    }

    List<Use> uses() {
        return uses;
    }

    private static Use named(List<Use> uses, String name) {
        String wanted = Tokenizer.capitals(name);
        for (Use use : uses) if (Tokenizer.capitals(use.name).equals(wanted)) return use;
        return null;
    }

    /** The table that is called this here, or an error. */
    Use use(Name name) {
        Use use = named(uses, name.text());
        if (use != null) return use;
        String problem = "there is no table " + name.text() + " in this query.";
        if (named(later, name.text()) != null) {
            problem = name.text() + " is joined later, so this ON cannot use it yet.";
        }
        for (Use other : uses) {
            // FROM students AS s gives the table a new name, and the old one is gone.
            if (!Tokenizer.capitals(other.table.name()).equals(Tokenizer.capitals(name.text()))) {
                continue;
            }
            problem = other.table.name() + " is called " + other.name + " in this query.";
        }
        List<String> names = uses.stream().map(Use::name).toList();
        String list = names.size() == 1 ? " The table is " : " The tables are ";
        throw new SqlException(sql, name.span(), problem + list + Binder.someOf(names) + ".");
    }

    /** The place of a column in a joined row, or an error if there is none or more than one. */
    int place(Expression.Column column) {
        if (column.table() != null) {
            Use use = use(column.table());
            int place = use.table.column(column.name());
            if (place >= 0) return use.first + place;
            throw noColumn(sql, column.span(), column.name(), List.of(use), false);
        }
        List<Use> found = having(column.name());
        if (found.size() == 1) {
            return found.getFirst().first + found.getFirst().table.column(column.name());
        }
        if (found.isEmpty()) {
            for (Use use : later) {
                if (use.table.column(column.name()) < 0) continue;
                throw new SqlException(
                        sql,
                        column.span(),
                        column.name()
                                + " belongs to "
                                + use.name
                                + ", which is joined later, so this ON cannot use it yet");
            }
            throw noColumn(sql, column.span(), column.name(), uses, true);
        }
        List<String> choices =
                found.stream()
                        .map(use -> SqlWriter.name(use.name) + "." + SqlWriter.name(column.name()))
                        .toList();
        throw new SqlException(
                sql,
                column.span(),
                (found.size() == 2 ? "two" : "several")
                        + " tables have a column "
                        + column.name()
                        + ", so say which one you mean: "
                        + Binder.either(choices));
    }

    /** Whether a column of this name, without its table, can only be found elsewhere. */
    boolean lacks(String column) {
        return having(column).isEmpty();
    }

    private List<Use> having(String column) {
        return uses.stream().filter(use -> use.table.column(column) >= 0).toList();
    }

    Column column(int place) {
        for (Use use : uses.reversed()) {
            if (place >= use.first) return use.table.columns().get(place - use.first);
        }
        throw new IllegalArgumentException("no column at " + place);
    }

    /**
     * MySQL reads "Chennai" as a text, and Rowcast reads it as a name, so that mistake gets its own
     * advice. Where only a name can stand, the advice would be wrong.
     */
    static SqlException noColumn(
            String sql, Span span, String name, List<Use> uses, boolean canBeText) {
        var problem = new StringBuilder("there is no column ").append(name);
        List<String> tables = uses.stream().map(Use::name).toList();
        problem.append(" in ").append(Binder.either(tables)).append(".");
        var names = new ArrayList<String>();
        for (Use use : uses) {
            for (Column column : use.table.columns()) {
                if (!names.contains(column.name())) names.add(column.name());
            }
        }
        String meant = Spelling.closestName(name, names);
        boolean quoted = sql.charAt(span.start()) == '"';
        if (meant != null) problem.append(" Did you mean ").append(meant).append("?");
        if (canBeText && (quoted || meant == null)) {
            String text = "'" + name.replace("'", "''") + "'";
            problem.append(" A text needs single quotes: ").append(text).append(".");
        }
        if (meant == null) {
            problem.append(" The columns are ").append(Binder.someOf(names)).append(".");
        }
        return new SqlException(sql, span, problem.toString());
    }
}
