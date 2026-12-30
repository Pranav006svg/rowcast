package rowcast.query;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import rowcast.row.Value;

/** How values of the same kind are compared, and how a text becomes a date. */
final class Values {
    static final Value TRUE = new Value.Bool(true);
    static final Value FALSE = new Value.Bool(false);

    private Values() {}

    static Value truth(boolean yes) {
        return yes ? TRUE : FALSE;
    }

    /** For ORDER BY, which needs a place for null: before everything else, as in MySQL. */
    static int order(Value a, Value b) {
        if (a instanceof Value.Null || b instanceof Value.Null) {
            return Boolean.compare(b instanceof Value.Null, a instanceof Value.Null);
        }
        return compare(a, b);
    }

    /**
     * Compares two values that are not null. The order must be the one of {@link
     * rowcast.index.BPlusTree}, or a query would give other rows with an index than without.
     */
    static int compare(Value a, Value b) {
        return switch (a) {
            case Value.Int(long x) when b instanceof Value.Int(long y) -> Long.compare(x, y);
            case Value.Int x -> decimal(x).compareTo(decimal(b));
            case Value.Decimal(BigDecimal x) -> x.compareTo(decimal(b)); // 1.5 and 1.50 are equal.
            case Value.Text(String x) -> compare(x, ((Value.Text) b).value());
            case Value.Bool(boolean x) -> Boolean.compare(x, ((Value.Bool) b).value());
            case Value.Date(LocalDate x) -> x.compareTo(((Value.Date) b).value());
            case Value.Null none -> throw new IllegalArgumentException("null has no order here");
        };
    }

    /**
     * Numbers that are equal can look different: 2, 2.0 and 2.00. This gives the same value for all
     * of them, so that a hash table finds them in one place.
     */
    static Value sameForEqual(Value value) {
        if (!(value instanceof Value.Decimal(BigDecimal number))) return value;
        BigDecimal shortest = number.stripTrailingZeros();
        boolean whole = shortest.scale() <= 0;
        if (whole && (long) shortest.precision() - shortest.scale() <= 19) {
            try {
                return new Value.Int(shortest.longValueExact());
            } catch (ArithmeticException tooLarge) {
                // Then no integer is equal to it.
            }
        }
        return new Value.Decimal(shortest);
    }

    /**
     * Of 1.5 and 1.50, which are equal, always the first. Without this, the one that a group shows
     * would depend on which came first.
     */
    static Value shorter(Value a, Value b) {
        boolean second =
                a instanceof Value.Decimal(BigDecimal x)
                        && b instanceof Value.Decimal(BigDecimal y)
                        && y.scale() < x.scale();
        return second ? b : a;
    }

    static BigDecimal decimal(Value number) {
        return switch (number) {
            case Value.Int(long whole) -> BigDecimal.valueOf(whole);
            case Value.Decimal(BigDecimal decimal) -> decimal;
            default -> throw new IllegalArgumentException("not a number: " + number);
        };
    }

    /**
     * By the numbers of the characters, like the UTF-8 bytes in an index. Java's own compareTo
     * looks at halves of characters and puts an emoji before some letters with a lower number.
     */
    private static int compare(String a, String b) {
        int shorter = Math.min(a.length(), b.length());
        for (int i = 0; i < shorter; i++) {
            if (a.charAt(i) != b.charAt(i)) {
                return Integer.compare(a.codePointAt(i), b.codePointAt(i));
            }
        }
        return Integer.compare(a.length(), b.length());
    }

    /** Reads a date such as 2026-12-29, or returns null if there is no such day. */
    static Value.Date date(String text) {
        if (text.length() != 10) return null;
        for (int i = 0; i < 10; i++) {
            char c = text.charAt(i);
            boolean right = i == 4 || i == 7 ? c == '-' : c >= '0' && c <= '9';
            if (!right) return null;
        }
        int year = Integer.parseInt(text.substring(0, 4));
        int month = Integer.parseInt(text.substring(5, 7));
        int day = Integer.parseInt(text.substring(8));
        if (year < 1 || month < 1 || month > 12 || day < 1) return null;
        if (day > YearMonth.of(year, month).lengthOfMonth()) return null;
        return new Value.Date(LocalDate.of(year, month, day));
    }
}
