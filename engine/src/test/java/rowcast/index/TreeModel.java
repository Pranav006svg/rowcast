package rowcast.index;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.NavigableMap;
import java.util.Random;
import java.util.TreeMap;
import rowcast.row.RowAddress;
import rowcast.row.Value;

/**
 * What a tree should contain, kept in Java's own sorted map. It orders values by their meaning and
 * shares no code with {@link KeyFormat}, so a mistake there cannot hide here.
 */
final class TreeModel {
    record Pair(Value key, RowAddress row) {}

    private static final Comparator<Value> BY_VALUE = TreeModel::compare;
    private static final Comparator<RowAddress> BY_ADDRESS =
            Comparator.comparingInt(RowAddress::page).thenComparingInt(RowAddress::slot);

    /** For each key its rows, and where each pair is in the list below. */
    private final NavigableMap<Value, NavigableMap<RowAddress, Integer>> rows =
            new TreeMap<>(BY_VALUE);

    private final List<Pair> pairs = new ArrayList<>(); // To pick one at random quickly.

    private static int compare(Value a, Value b) {
        if (a.getClass() != b.getClass()) return kind(a) - kind(b);
        return switch (a) {
            case Value.Null() -> 0;
            case Value.Int(long number) -> Long.compare(number, ((Value.Int) b).value());
            case Value.Decimal(BigDecimal number) -> number.compareTo(((Value.Decimal) b).value());
            // By character number. String.compareTo would put an emoji before some other letters.
            case Value.Text(String text) -> compare(text, ((Value.Text) b).value());
            case Value.Bool(boolean yes) -> Boolean.compare(yes, ((Value.Bool) b).value());
            case Value.Date(LocalDate day) -> day.compareTo(((Value.Date) b).value());
        };
    }

    private static int compare(String a, String b) {
        int at = 0;
        while (at < a.length() && at < b.length()) {
            int order = Integer.compare(a.codePointAt(at), b.codePointAt(at));
            if (order != 0) return order;
            at += Character.charCount(a.codePointAt(at));
        }
        return Integer.compare(a.length(), b.length());
    }

    private static int kind(Value value) {
        return switch (value) {
            case Value.Null none -> 0;
            case Value.Int number -> 1;
            case Value.Decimal number -> 2;
            case Value.Text text -> 3;
            case Value.Bool yes -> 4;
            case Value.Date day -> 5;
        };
    }

    int size() {
        return pairs.size();
    }

    boolean insert(Value key, RowAddress row) {
        var same = rows.computeIfAbsent(key, k -> new TreeMap<>(BY_ADDRESS));
        if (same.putIfAbsent(row, pairs.size()) != null) return false;
        pairs.add(new Pair(key, row));
        return true;
    }

    Pair any(Random random) {
        return pairs.get(random.nextInt(pairs.size()));
    }

    Pair removeAny(Random random) {
        return remove(random.nextInt(pairs.size()));
    }

    /** The highest key, or null if there is none. */
    Value highest() {
        return rows.isEmpty() ? null : rows.lastKey();
    }

    /** The last pair in the order of the tree, so it comes out of the last leaf. */
    Pair removeHighest() {
        return remove(rows.lastEntry().getValue().lastEntry().getValue());
    }

    private Pair remove(int at) {
        Pair pair = pairs.get(at);
        Pair last = pairs.removeLast();
        if (at < pairs.size()) {
            pairs.set(at, last);
            rows.get(last.key).put(last.row, at);
        }
        var same = rows.get(pair.key);
        same.remove(pair.row);
        if (same.isEmpty()) rows.remove(pair.key);
        return pair;
    }

    List<RowAddress> find(Value key) {
        return rows.containsKey(key) ? List.copyOf(rows.get(key).keySet()) : List.of();
    }

    /** The first rows of a range, up to a limit. */
    List<RowAddress> scan(KeyRange range, int limit) {
        var part = rows;
        if (range.low() != null && range.high() != null) {
            if (compare(range.low(), range.high()) > 0) return List.of();
            part =
                    rows.subMap(
                            range.low(), range.lowIncluded(), range.high(), range.highIncluded());
        } else if (range.low() != null) {
            part = rows.tailMap(range.low(), range.lowIncluded());
        } else if (range.high() != null) {
            part = rows.headMap(range.high(), range.highIncluded());
        }
        var found = new ArrayList<RowAddress>();
        for (var same : part.values()) {
            for (var row : same.keySet()) {
                if (found.size() == limit) return found;
                found.add(row);
            }
        }
        return found;
    }

    static List<RowAddress> scan(BPlusTree tree, KeyRange range, int limit) {
        var found = new ArrayList<RowAddress>();
        var cursor = tree.scan(range);
        while (found.size() < limit && cursor.next()) found.add(cursor.row());
        return found;
    }

    /** All kinds. Many keys repeat, some are close to the longest allowed. */
    static Value randomKey(Random random) {
        return switch (random.nextInt(40)) {
            case 0 -> Value.NULL;
            case 1 -> new Value.Bool(random.nextBoolean());
            case 2, 3, 4, 5, 6, 7 -> new Value.Int(random.nextInt(4_000) - 2_000);
            case 8, 9, 10 -> new Value.Int(random.nextLong());
            case 11, 12, 13, 14, 15, 16, 17 ->
                    new Value.Decimal(
                            BigDecimal.valueOf(random.nextInt(20_000) - 10_000, random.nextInt(4)));
            case 18, 19, 20, 21, 22 ->
                    new Value.Date(LocalDate.ofEpochDay(random.nextInt(40_000) - 20_000));
            case 23, 24, 25, 26 -> new Value.Text(randomText(random, 200));
            default -> new Value.Text(randomText(random, 12));
        };
    }

    /** Letters take one to four bytes, so 150 of them stay below the limit of 650. */
    private static String randomText(Random random, int longest) {
        var letters = new String[] {"a", "b", "Z", "é", "ச", "\uffee", "🚆"};
        var text = new StringBuilder();
        for (int n = random.nextInt(longest + 1) * 3 / 4; n > 0; n--) {
            text.append(letters[random.nextInt(letters.length)]);
        }
        return text.toString();
    }
}
