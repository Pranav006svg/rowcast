package rowcast.index;

import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import rowcast.row.Value;

/**
 * Turns a value into bytes that sort like the value, so the tree can compare any two keys byte by
 * byte without knowing what they mean. The first byte is the kind, as in a stored row, so nulls
 * come first and kinds never mix. An integer 2 and a decimal 2 are different keys: whoever searches
 * a decimal column must first turn the searched value into a decimal.
 *
 * <pre>
 * 0 null
 * 1 integer   8 bytes, sign bit flipped
 * 2 decimal   sign: 0, 1 or 2 for negative, zero or positive
 *             exponent: 4 bytes, sign bit flipped
 *             digits: two per byte, plus one, then a zero byte
 *             for a negative number, all bits of the exponent and digits are flipped
 * 3 text      UTF-8 bytes
 * 4 boolean   0 or 1
 * 5 date      4 bytes, days since 1 January 1970, sign bit flipped
 * </pre>
 *
 * <p>Equal numbers give equal bytes, so 1.5 finds 1.50. What was written originally is in the row.
 */
final class KeyFormat {
    /** Keeps a node large enough for six of the longest keys, so that a split always works. */
    static final int MAX_LENGTH = 650;

    private static final byte NULL = 0;
    private static final byte INT = 1;
    private static final byte DECIMAL = 2;
    private static final byte TEXT = 3;
    private static final byte BOOL = 4;
    private static final byte DATE = 5;

    private static final byte NEGATIVE = 0;
    private static final byte ZERO = 1;
    private static final byte POSITIVE = 2;

    private KeyFormat() {}

    static byte[] encode(Value value) {
        byte[] key =
                switch (value) {
                    case Value.Null() -> new byte[] {NULL};
                    // Minus one is ffff... in memory and would sort after 1. Flipping the sign bit
                    // moves all negative numbers below zero.
                    case Value.Int(long number) ->
                            ByteBuffer.allocate(9)
                                    .put(INT)
                                    .putLong(number ^ Long.MIN_VALUE)
                                    .array();
                    case Value.Decimal(BigDecimal number) -> decimal(number);
                    case Value.Text text -> text(text);
                    case Value.Bool(boolean yes) -> new byte[] {BOOL, (byte) (yes ? 1 : 0)};
                    case Value.Date(LocalDate day) ->
                            ByteBuffer.allocate(5)
                                    .put(DATE)
                                    .putInt((int) day.toEpochDay() ^ Integer.MIN_VALUE)
                                    .array();
                };
        if (key.length > MAX_LENGTH) throw new KeyTooLongException(key.length);
        return key;
    }

    /**
     * Every number except zero can be written in one way as 0.ddd times a power of ten, where the
     * first and last digit are not zero: 1.50 is 0.15 times 10 to the 1. A larger power means a
     * larger number, and with equal powers the digits decide from left to right.
     */
    private static byte[] decimal(BigDecimal number) {
        if (number.signum() == 0) return new byte[] {DECIMAL, ZERO};
        BigDecimal shortest = number.stripTrailingZeros();
        String digits = shortest.unscaledValue().abs().toString();
        long exponent = (long) digits.length() - shortest.scale();
        if (exponent != (int) exponent) {
            throw new IllegalArgumentException("decimal exponent out of range: " + exponent);
        }
        boolean negative = number.signum() < 0;
        // For negative numbers the larger one is the smaller, so everything after the sign is
        // turned around. The zero byte at the end is what makes -0.12 come after -0.123.
        int flip = negative ? 0xff : 0;

        var out = new ByteArrayOutputStream();
        out.write(DECIMAL);
        out.write(negative ? NEGATIVE : POSITIVE);
        int sortable = (int) exponent ^ Integer.MIN_VALUE;
        for (int shift = 24; shift >= 0; shift -= 8) out.write((sortable >>> shift) ^ flip);
        for (int i = 0; i < digits.length(); i += 2) {
            int first = digits.charAt(i) - '0';
            int second = i + 1 < digits.length() ? digits.charAt(i + 1) - '0' : 0;
            out.write((first * 10 + second + 1) ^ flip);
        }
        out.write(flip);
        return out.toByteArray();
    }

    /** UTF-8 sorts like the characters' numbers, so Z comes before a, and é after both. */
    private static byte[] text(Value.Text text) {
        byte[] utf8 = text.utf8();
        byte[] key = new byte[1 + utf8.length];
        key[0] = TEXT;
        System.arraycopy(utf8, 0, key, 1, utf8.length);
        return key;
    }

    /** The value in its shortest form, for people to read: 1.50 comes back as 1.5. */
    static String describe(byte[] key) {
        ByteBuffer in = ByteBuffer.wrap(key);
        return switch (in.get()) {
            case NULL -> "null";
            case INT -> Long.toString(in.getLong() ^ Long.MIN_VALUE);
            case DECIMAL -> describeDecimal(in);
            case TEXT -> new String(key, 1, key.length - 1, StandardCharsets.UTF_8);
            case BOOL -> in.get() == 0 ? "false" : "true";
            case DATE -> LocalDate.ofEpochDay(in.getInt() ^ Integer.MIN_VALUE).toString();
            default -> throw new IllegalStateException("unknown kind of key: " + key[0]);
        };
    }

    private static String describeDecimal(ByteBuffer in) {
        byte sign = in.get();
        if (sign == ZERO) return "0";
        int flip = sign == NEGATIVE ? 0xff : 0;
        int exponent = in.getInt() ^ Integer.MIN_VALUE ^ (sign == NEGATIVE ? -1 : 0);
        var digits = new StringBuilder();
        while (in.remaining() > 1) {
            int pair = ((in.get() & 0xff) ^ flip) - 1;
            digits.append((char) ('0' + pair / 10)).append((char) ('0' + pair % 10));
        }
        var number = new BigDecimal(new BigInteger(digits.toString()), digits.length() - exponent);
        if (sign == NEGATIVE) number = number.negate();
        number = number.stripTrailingZeros();
        // Written out in full, 1E+30000 would be thirty thousand digits.
        return Math.abs((long) exponent) > 30 ? number.toString() : number.toPlainString();
    }
}
