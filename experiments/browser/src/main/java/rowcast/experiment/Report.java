package rowcast.experiment;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * Everything that must come out the same on the JVM and in the browser: workload checksums, the
 * engine itself, and the library calls it expects to use. Not available in TeaVM 0.17.1:
 * ByteBuffer.slice(int, int), Arrays.compareUnsigned(byte[], byte[]) and ReentrantReadWriteLock.
 */
final class Report {
    private Report() {}

    record Pair(int a, String b) {}

    static String text() {
        var out = new StringBuilder();
        for (String name : Work.NAMES) line(out, name + " " + Work.run(name));
        line(out, new BigDecimal("10.25").divide(new BigDecimal("3"), 4, RoundingMode.HALF_UP));
        line(out, LocalDate.parse("2026-12-22").toEpochDay());
        line(out, String.format("%5d|%.2f|%s", 7, 1.5, "x"));
        line(out, ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putInt(1).get(0));
        line(out, new Pair(1, "z") + " " + new Pair(1, "z").equals(new Pair(1, "z")));
        line(
                out,
                List.of(3, 1, 2).stream()
                        .sorted()
                        .map(String::valueOf)
                        .collect(Collectors.joining(",")));
        line(out, new TreeMap<>(Map.of(1, "a", 5, "b")).floorKey(4));
        line(out, "overflow " + throwsError(() -> Math.addExact(Long.MAX_VALUE, 1L)));
        Object text = "s";
        line(out, "bad cast " + throwsError(() -> ((Integer) text).intValue()));
        int[] two = new int[2];
        line(out, "bad index " + throwsError(() -> two[text.hashCode()]++));
        for (String result : EngineCheck.results()) line(out, result);
        for (String result : TreeCheck.results()) line(out, result);
        for (String result : SqlCheck.results()) line(out, result);
        for (String result : QueryCheck.results()) line(out, result);
        return out.toString();
    }

    private static void line(StringBuilder out, Object value) {
        out.append(value).append('\n');
    }

    private static String throwsError(Runnable action) {
        try {
            action.run();
            return "missed";
        } catch (ArithmeticException | ClassCastException | IndexOutOfBoundsException e) {
            return "caught";
        }
    }
}
