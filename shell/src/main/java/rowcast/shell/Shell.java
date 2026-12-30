package rowcast.shell;

import java.io.PrintStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import rowcast.catalog.Column;
import rowcast.catalog.Index;
import rowcast.catalog.Table;
import rowcast.query.Database;
import rowcast.query.JoinMethod;
import rowcast.query.Result;
import rowcast.sql.Letters;
import rowcast.sql.SqlException;
import rowcast.sql.Token;
import rowcast.sql.Tokenizer;
import rowcast.storage.Storage;
import rowcast.trace.Trace;
import rowcast.trace.TraceEvent;

/**
 * Reads lines, runs a statement at each semicolon, and prints the answer as a table. It knows
 * nothing about where lines come from, so tests can type too.
 */
final class Shell implements AutoCloseable {
    private static final int PAGES_IN_MEMORY = 1_000; // 4 MB.

    private static final String HELP =
            """
            Type SQL and end it with a semicolon. It may go over several lines.
              .tables        the tables, their columns and indexes
              .steps on      show how each query runs, row by row (.steps off to stop)
              .indexes off   read whole tables, to see what an index saves (.indexes on again)
              .join loop     join with a nested loop (or: .join hash, .join index)
              .join auto     let a simple rule choose again
              .check         read everything and look for damage
              .quit          leave\
            """;

    private final PrintStream out;
    private final Database database;
    private final Steps steps = new Steps();
    private final StringBuilder text = new StringBuilder();
    private boolean showSteps;
    private JoinMethod asked; // Null if the engine chooses.
    private final List<TraceEvent.JoinChosen> otherwise = new ArrayList<>();
    private final Set<Integer> pages = new HashSet<>(); // The ones the last statement looked at.
    private boolean finished;
    private boolean failed;

    Shell(Storage storage, PrintStream out) {
        this.out = out;
        this.database = new Database(storage, PAGES_IN_MEMORY, Trace.to(this::happened));
    }

    private void happened(TraceEvent event) {
        if (event instanceof TraceEvent.PoolHit(int page, int frame)) pages.add(page);
        if (event instanceof TraceEvent.PoolMiss(int page, int frame)) pages.add(page);
        if (event instanceof TraceEvent.JoinChosen join) {
            if (asked != null && !join.method().equals(asked.words)) otherwise.add(join);
        }
        if (showSteps) steps.happened(event);
    }

    private void joinWith(JoinMethod method) {
        asked = method;
        database.joinWith(method);
    }

    /**
     * The only way to the screen. A name, a text or a whole file can come from someone else, and
     * some characters are commands to a terminal: they can move the cursor or hide a line.
     */
    private void print(String lines) {
        var clean = new StringBuilder();
        lines.codePoints()
                .map(letter -> letter == '\n' || Letters.canBeShown(letter) ? letter : '\ufffd')
                .forEach(clean::appendCodePoint);
        out.println(clean);
    }

    /** Whether a statement has begun and its semicolon is missing. */
    boolean waiting() {
        return !text.isEmpty();
    }

    boolean finished() {
        return finished;
    }

    /** Whether anything went wrong so far. */
    boolean failed() {
        return failed;
    }

    void line(String line) {
        if (!waiting() && line.isBlank()) return;
        if (!waiting() && line.strip().startsWith(".")) {
            command(line.strip());
            return;
        }
        text.append(line).append('\n');
        while (waiting()) {
            int end = endOfStatement();
            if (end < 0) return;
            String sql = text.substring(0, end).strip();
            text.delete(0, end);
            if (!sql.isEmpty()) run(sql);
        }
    }

    /** Runs what is left, if the last semicolon was forgotten. */
    void end() {
        if (!text.toString().isBlank()) run(text.toString().strip());
        text.setLength(0);
    }

    /**
     * The place after the first semicolon that is not inside a text or a comment, or -1. Drops
     * comments and semicolons that have no statement before them.
     */
    private int endOfStatement() {
        try {
            List<Token> tokens = Tokenizer.tokens(text.toString());
            if (tokens.getFirst().kind() == Token.Kind.END) {
                text.setLength(0);
                return 0;
            }
            for (Token token : tokens) {
                boolean semicolon = token.kind() == Token.Kind.SYMBOL && token.value().equals(";");
                if (!semicolon) continue;
                int end = token.span().end();
                if (token != tokens.getFirst()) return end;
                text.delete(0, end);
                return 0;
            }
            return -1;
        } catch (SqlException e) {
            // A quote may be closed on the next line. After a semicolon it was probably forgotten.
            return text.toString().strip().endsWith(";") ? text.length() : -1;
        }
    }

    private void command(String command) {
        switch (command) {
            case ".help" -> print(HELP);
            case ".quit", ".exit" -> finished = true;
            case ".tables" -> tables();
            case ".steps on" -> showSteps = true;
            case ".steps off" -> showSteps = false;
            case ".indexes on" -> database.useIndexes(true);
            case ".indexes off" -> database.useIndexes(false);
            case ".join loop" -> joinWith(JoinMethod.NESTED_LOOP);
            case ".join hash" -> joinWith(JoinMethod.HASH);
            case ".join index" -> joinWith(JoinMethod.INDEX);
            case ".join auto" -> joinWith(null);
            case ".check" ->
                    attempt(() -> {
                        database.check();
                        print("Everything fits together.");
                    });
            default -> {
                failed = true;
                print("There is no command " + command + ". Type .help for a list.");
            }
        }
    }

    private void tables() {
        if (database.tables().isEmpty()) print("There are no tables yet.");
        for (Table table : database.tables()) {
            print(table.name());
            for (Column column : table.columns()) {
                String rule = column.primaryKey() ? " PRIMARY KEY" : "";
                if (column.notNull() && !column.primaryKey()) rule = " NOT NULL";
                print("  " + column.name() + " " + column.type() + rule);
            }
            for (Index index : table.indexes()) {
                if (index.primaryKey()) continue;
                String column = table.columns().get(index.column()).name();
                print("  index " + index.name() + " on " + column);
            }
        }
    }

    private void run(String sql) {
        attempt(() -> {
            pages.clear();
            steps.clear();
            otherwise.clear();
            Result result = database.run(sql);
            int visited = pages.size();
            // There is no log yet, so this is what keeps a change if the window is closed.
            if (!(result instanceof Result.Rows)) database.flush();
            if (showSteps) steps.lines().forEach(this::print);
            for (var join : otherwise) {
                print("Step " + join.step() + " is a " + join.method() + ": " + join.why() + ".");
            }
            switch (result) {
                case Result.Created(String what) -> print("Made " + what + ".");
                case Result.Changed(String how, long rows) ->
                        print(count(rows, "row") + " " + how + ".");
                case Result.Rows rows -> {
                    if (!rows.rows().isEmpty()) TextTable.lines(rows).forEach(this::print);
                    print(
                            count(rows.rows().size(), "row")
                                    + " ("
                                    + count(visited, "page")
                                    + " visited)");
                }
            }
        });
        print("");
    }

    private static String count(long number, String what) {
        return number + " " + what + (number == 1 ? "" : "s");
    }

    private void attempt(Runnable action) {
        try {
            action.run();
        } catch (SqlException e) {
            failed = true;
            print(e.getMessage());
        } catch (RuntimeException e) {
            failed = true;
            print("Rowcast itself failed: " + e.getMessage());
        }
    }

    @Override
    public void close() {
        database.close();
    }

    /** Turns the events of one query into lines, with the steps as in a staircase. */
    private static final class Steps {
        private static final int MOST_LINES = 200;

        private final List<TraceEvent.PlanStep> plan = new ArrayList<>();
        private final List<TraceEvent> events = new ArrayList<>();
        private long[] given = {}; // How many rows each step gave.
        private int left;

        void clear() {
            plan.clear();
            events.clear();
            given = new long[0];
            left = 0;
        }

        void happened(TraceEvent event) {
            switch (event) {
                case TraceEvent.PlanStep step -> {
                    plan.add(step);
                    given = new long[plan.size()];
                }
                case TraceEvent.RowAsked asked -> keep(event);
                case TraceEvent.ConditionTested tested -> keep(event);
                case TraceEvent.RowGiven(int step, var values) -> {
                    given[step]++;
                    keep(event);
                }
                case TraceEvent.RowsEnded ended -> keep(event);
                case TraceEvent.StepRestarted again -> keep(event);
                case TraceEvent.JoinAlone alone -> keep(event);
                case TraceEvent.HashStored stored -> keep(event);
                case TraceEvent.HashSearched searched -> keep(event);
                case TraceEvent.IndexSearched searched -> keep(event);
                case TraceEvent.RowGrouped grouped -> keep(event);
                default -> {}
            }
        }

        private void keep(TraceEvent event) {
            if (events.size() < MOST_LINES) events.add(event);
            else left++;
        }

        List<String> lines() {
            var lines = new ArrayList<String>();
            var depths = new int[plan.size()];
            if (!plan.isEmpty()) draw(plan.getLast(), 0, depths, lines);
            if (!plan.isEmpty()) lines.add("");
            for (TraceEvent event : events) {
                lines.add(
                        switch (event) {
                            case TraceEvent.RowAsked(int step) -> line(depths, step, "next?");
                            case TraceEvent.ConditionTested(int step, var condition, var answer) ->
                                    line(depths, step, "   " + condition + " is " + answer);
                            case TraceEvent.RowGiven(int step, var values) ->
                                    line(depths, step, "-> " + String.join(", ", values));
                            case TraceEvent.RowsEnded(int step) -> line(depths, step, "-> no more");
                            case TraceEvent.StepRestarted(int step) ->
                                    line(depths, step, "from the start again");
                            case TraceEvent.HashStored(int step, var key, int rows) ->
                                    line(
                                            depths,
                                            step,
                                            rows == 0
                                                    ? "   NULL fits nothing, so not stored"
                                                    : "   stored under "
                                                            + String.join(", ", key)
                                                            + ", which now has "
                                                            + count(rows, "row"));
                            case TraceEvent.HashSearched(int step, var key, int rows) ->
                                    line(
                                            depths,
                                            step,
                                            "   look under "
                                                    + String.join(", ", key)
                                                    + ": "
                                                    + count(rows, "row"));
                            case TraceEvent.IndexSearched(int step, var key) ->
                                    line(depths, step, "look up " + key);
                            case TraceEvent.RowGrouped(int step, var keys, boolean isNew) ->
                                    line(
                                            depths,
                                            step,
                                            keys.isEmpty()
                                                    ? "   into the one group"
                                                    : "   into "
                                                            + (isNew ? "a new group " : "group ")
                                                            + String.join(", ", keys));
                            case TraceEvent.JoinAlone(int step, boolean kept) ->
                                    line(
                                            depths,
                                            step,
                                            "   no partner, " + (kept ? "so NULLs" : "dropped"));
                            default -> throw new IllegalStateException("not kept: " + event);
                        });
            }
            if (left > 0) lines.add("... and " + left + " more lines");
            if (plan.size() > 1) {
                var tables = plan.stream().filter(step -> step.below().isEmpty());
                lines.add("");
                lines.add(
                        "Rows looked at: "
                                + tables.map(step -> given[step.step()] + " by step " + step.step())
                                        .collect(Collectors.joining(", ")));
            }
            if (!plan.isEmpty()) lines.add("");
            return lines.stream().map(String::stripTrailing).collect(Collectors.toList());
        }

        /** A step, then the ones below it, each a little further to the right. */
        private void draw(TraceEvent.PlanStep step, int depth, int[] depths, List<String> lines) {
            depths[step.step()] = depth;
            lines.add(line(depths, step.step(), step.label()));
            for (int below : step.below()) draw(plan.get(below), depth + 1, depths, lines);
        }

        private static String line(int[] depths, int step, String text) {
            return step + "  " + "  ".repeat(depths[step]) + text;
        }
    }
}
