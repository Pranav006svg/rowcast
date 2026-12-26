package rowcast.index;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.LocalDate;
import java.util.List;
import java.util.Random;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import rowcast.row.RowAddress;
import rowcast.row.Value;

class KeyFormatTest {
    private static final RowAddress ROW = new RowAddress(1, 1);

    private static int compareAsKeys(Value a, Value b) {
        return Integer.signum(
                Entry.compare(
                        Entry.of(KeyFormat.encode(a), ROW), Entry.of(KeyFormat.encode(b), ROW)));
    }

    private static Value decimal(String text) {
        return new Value.Decimal(new BigDecimal(text));
    }

    private static Value date(String text) {
        return new Value.Date(LocalDate.parse(text));
    }

    /** Written out by hand, from lowest to highest, so this does not depend on any other code. */
    @Test
    void everyKindSortsCorrectly() {
        List<Value> ordered =
                List.of(
                        Value.NULL,
                        new Value.Int(Long.MIN_VALUE),
                        new Value.Int(-256),
                        new Value.Int(-2),
                        new Value.Int(-1),
                        new Value.Int(0),
                        new Value.Int(1),
                        new Value.Int(255),
                        new Value.Int(256),
                        new Value.Int(Long.MAX_VALUE),
                        decimal("-1E+30000"),
                        decimal("-100"),
                        decimal("-99.99"),
                        decimal("-10"),
                        decimal("-9.5"),
                        decimal("-1.51"),
                        decimal("-1.5"),
                        decimal("-1.05"),
                        decimal("-1"),
                        decimal("-0.123"),
                        decimal("-0.12"),
                        decimal("-0.012"),
                        decimal("-1E-30000"),
                        decimal("0"),
                        decimal("1E-30000"),
                        decimal("0.012"),
                        decimal("0.12"),
                        decimal("0.123"),
                        decimal("1"),
                        decimal("1.05"),
                        decimal("1.5"),
                        decimal("1.51"),
                        decimal("9.5"),
                        decimal("10"),
                        decimal("99.99"),
                        decimal("100"),
                        decimal("1E+30000"),
                        new Value.Text(""),
                        new Value.Text("\0"),
                        new Value.Text("10"),
                        new Value.Text("9"),
                        new Value.Text("Zoe"),
                        new Value.Text("a"),
                        new Value.Text("a\0"),
                        new Value.Text("ab"),
                        new Value.Text("b"),
                        new Value.Text("é"),
                        new Value.Text("சென்னை"),
                        new Value.Text("\uffee"), // Above the halves of an emoji, below an emoji.
                        new Value.Text("🚆"),
                        new Value.Bool(false),
                        new Value.Bool(true),
                        date("0001-01-01"),
                        date("1969-12-31"),
                        date("1970-01-01"),
                        date("2026-12-26"),
                        date("9999-12-31"));
        for (int i = 0; i < ordered.size(); i++) {
            for (int j = 0; j < ordered.size(); j++) {
                assertEquals(
                        Integer.compare(i, j),
                        compareAsKeys(ordered.get(i), ordered.get(j)),
                        ordered.get(i) + " against " + ordered.get(j));
            }
        }
    }

    @Test
    void equalNumbersGiveEqualKeys() {
        for (var group :
                List.of(
                        List.of("1.5", "1.50", "1.500", "15E-1", "0.15E+1"),
                        List.of("0", "0.00", "0E+5", "-0.0"),
                        List.of("-100", "-1E+2", "-100.0"))) {
            byte[] first = KeyFormat.encode(decimal(group.getFirst()));
            for (String same : group) {
                assertArrayEquals(first, KeyFormat.encode(decimal(same)), same);
            }
        }
    }

    @Test
    void randomDecimalsSortLikeTheLibrarySortsThem() {
        var random = new Random(20261226);
        for (int i = 0; i < 200_000; i++) {
            BigDecimal a = randomDecimal(random);
            // Half of the time a close neighbour, where mistakes in the last digits show.
            BigDecimal b =
                    random.nextBoolean()
                            ? randomDecimal(random)
                            : a.add(new BigDecimal(BigInteger.valueOf(random.nextInt(3) - 1), 6));
            assertEquals(
                    a.compareTo(b),
                    compareAsKeys(new Value.Decimal(a), new Value.Decimal(b)),
                    a + " against " + b);
        }
    }

    private static BigDecimal randomDecimal(Random random) {
        var digits = new BigInteger(random.nextInt(1, 70), random);
        if (random.nextBoolean()) digits = digits.negate();
        return new BigDecimal(digits, random.nextInt(-4, 12));
    }

    @Test
    void aKeyThatIsTooLongIsAClearError() {
        assertEquals(650, KeyFormat.encode(new Value.Text("x".repeat(649))).length);
        // Counted in bytes, not letters: é takes two.
        for (Value tooLong :
                List.of(
                        new Value.Text("x".repeat(650)),
                        new Value.Text("é".repeat(325)),
                        decimal("1".repeat(1300)))) {
            var error = assertThrows(KeyTooLongException.class, () -> KeyFormat.encode(tooLong));
            assertEquals(
                    "an indexed value can take at most 650 bytes, but this one takes "
                            + (tooLong instanceof Value.Text ? 651 : 657),
                    error.getMessage());
        }
    }

    @Test
    void halfACharacterIsRefused() {
        assertThrows(
                IllegalArgumentException.class,
                () -> KeyFormat.encode(new Value.Text("broken \ud83d")));
    }

    @Test
    void keysCanBeRead() {
        Stream.of("0", "1.5", "-1.5", "-0.012", "1200", "123456.789")
                .forEach(text -> assertEquals(text, describe(decimal(text))));
        assertEquals("1.5", describe(decimal("1.50")));
        assertEquals("-7", describe(new Value.Int(-7)));
        assertEquals("சென்னை", describe(new Value.Text("சென்னை")));
        assertEquals("true", describe(new Value.Bool(true)));
        assertEquals("1969-12-31", describe(date("1969-12-31")));
        assertEquals("null", describe(Value.NULL));
    }

    private static String describe(Value value) {
        return KeyFormat.describe(KeyFormat.encode(value));
    }

    @Test
    void rowsWithTheSameKeyAreOrderedByAddress() {
        byte[] key = KeyFormat.encode(new Value.Text("Chennai"));
        var ordered =
                Stream.of(
                                Entry.FIRST,
                                new RowAddress(1, 0),
                                new RowAddress(1, 200),
                                new RowAddress(2, 0),
                                new RowAddress(256, 0),
                                Entry.LAST)
                        .map(row -> Entry.of(key, row))
                        .toList();
        for (int i = 1; i < ordered.size(); i++) {
            assertEquals(-1, Integer.signum(Entry.compare(ordered.get(i - 1), ordered.get(i))));
        }
        assertEquals(new RowAddress(256, 0), Entry.row(ordered.get(4)));
        assertEquals(7, Entry.child(Entry.withChild(ordered.get(4), 7)));
        assertArrayEquals(ordered.get(4), Entry.withoutChild(Entry.withChild(ordered.get(4), 7)));
    }
}
