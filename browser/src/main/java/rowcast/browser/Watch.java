package rowcast.browser;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.LongSupplier;
import rowcast.trace.TraceEvent;
import rowcast.trace.TraceEvent.PlanStep.Kind;

/**
 * Listens to the engine. It keeps the events of one statement for the player, and it stops the
 * engine when a limit is reached: the engine tells everything it does, and never does much between
 * two events, so a listener that throws an exception stops it soon. What was half done is then
 * thrown away by {@link Session}.
 */
final class Watch {
    /** Reading a clock takes longer than most events. */
    private static final int EVENTS_BETWEEN_LOOKS = 256;

    private final Limits limits;
    private final LongSupplier clock;

    /** Which page is in each used place of the buffer pool. Goes on from statement to statement. */
    private final Map<Integer, Integer> pool = new TreeMap<>();

    private final List<TraceEvent> kept = new ArrayList<>();
    private final List<Integer> keepers = new ArrayList<>(); // Steps whose rows a sort holds.
    private boolean full;
    private long keptLetters;
    private long total;
    private int top;
    private long rows;
    private long rowLetters;
    private long lastRow;
    private long end;

    Watch(Limits limits, LongSupplier clock) {
        this.limits = limits;
        this.clock = clock;
    }

    void begin() {
        kept.clear();
        keepers.clear();
        full = false;
        keptLetters = total = rows = rowLetters = lastRow = 0;
        top = -1;
        end = clock.getAsLong() + limits.seconds() * 1_000_000_000L;
    }

    List<TraceEvent> kept() {
        return List.copyOf(kept);
    }

    /** All events, also those that were not kept. */
    long total() {
        return total;
    }

    Map<Integer, Integer> pool() {
        return new TreeMap<>(pool);
    }

    void happened(TraceEvent event) {
        total++;
        keep(event);
        switch (event) {
            case TraceEvent.PoolMiss(int page, int frame) -> pool.put(frame, page);
            case TraceEvent.PoolNew(int page, int frame) -> pool.put(frame, page);
            case TraceEvent.PoolEvict(int page, int frame) -> pool.remove(frame, page);
            case TraceEvent.PlanStep step -> {
                top = step.step(); // The last one is the top.
                if (step.kind() == Kind.SORT) keepers.add(step.below().getFirst());
            }
            case TraceEvent.RowGiven given -> {
                lastRow = letters(given.values());
                if (given.step() == top || keepers.contains(given.step())) hold(lastRow);
            }
            case TraceEvent.HashStored stored -> {
                if (stored.rows() > 0) hold(lastRow);
            }
            case TraceEvent.RowGrouped grouped -> {
                if (grouped.isNew()) hold(letters(grouped.keys()));
            }
            case TraceEvent.PageTaken taken -> {
                if (taken.page() >= limits.pages()) {
                    throw new Limits.Reached(
                            "your copy is full. It may have "
                                    + number(limits.pages())
                                    + " pages of 4 KB. Reset gives you a fresh one");
                }
            }
            default -> {}
        }
        if (total % EVENTS_BETWEEN_LOOKS == 0 && clock.getAsLong() - end > 0) {
            throw new Limits.Reached(
                    "it took too long. A statement may run for "
                            + limits.seconds()
                            + " seconds here");
        }
    }

    private void keep(TraceEvent event) {
        if (full) return;
        keptLetters += size(event);
        full = kept.size() == limits.events() || keptLetters > limits.keptLetters();
        if (!full) kept.add(event);
    }

    private void hold(long letters) {
        rows++;
        rowLetters += letters;
        if (rows <= limits.rows() && rowLetters <= limits.rowLetters()) return;
        String most = rows > limits.rows() ? number(limits.rows()) + " rows" : "10 MB of rows";
        throw new Limits.Reached(
                "it needed too much memory. A statement may hold "
                        + most
                        + " here, in its result, its sort, its groups and its hash tables together");
    }

    private static long size(TraceEvent event) {
        return switch (event) {
            case TraceEvent.RowGiven given -> letters(given.values());
            case TraceEvent.HashStored stored -> letters(stored.key());
            case TraceEvent.HashSearched searched -> letters(searched.key());
            case TraceEvent.RowGrouped grouped -> letters(grouped.keys());
            case TraceEvent.TreeNode node -> letters(node.keys());
            case TraceEvent.ConditionTested tested -> tested.condition().length();
            case TraceEvent.PlanStep step -> step.label().length();
            case TraceEvent.SqlToken token -> token.value().length();
            case TraceEvent.SqlNode node -> node.label().length();
            case TraceEvent.TreeInsert insert -> insert.key().length();
            default -> 0;
        };
    }

    /** With a little for each value itself, so that a row of a thousand nulls is not free. */
    private static long letters(List<String> values) {
        long letters = 0;
        for (String value : values) letters += value.length() + 8;
        return letters;
    }

    private static String number(int number) {
        return number < 1_000
                ? "" + number
                : number / 1_000 + "," + ("" + (1_000 + number % 1_000)).substring(1);
    }
}
