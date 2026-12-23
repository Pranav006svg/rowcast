package rowcast.row;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import rowcast.storage.Page;
import rowcast.storage.RowTooLargeException;

/**
 * Turns rows into bytes and back. Each value starts with a byte naming its kind, so a row can be
 * read without knowing its table.
 *
 * <pre>
 * created by: 8   deleted by: 8   number of values: 2   then for each value:
 *   0 null
 *   1 integer   8 bytes
 *   2 decimal   scale: 2, length: 2, digits as one whole number
 *   3 text      length: 2, UTF-8 bytes
 *   4 boolean   1 byte
 *   5 date      4 bytes, days since 1 January 1970
 * </pre>
 */
final class RowFormat {
    private static final int DELETED_BY = 8;
    private static final int HEADER = 18;

    private static final byte NULL = 0;
    private static final byte INT = 1;
    private static final byte DECIMAL = 2;
    private static final byte TEXT = 3;
    private static final byte BOOL = 4;
    private static final byte DATE = 5;

    private RowFormat() {}

    static byte[] encode(Row row) {
        var parts = new ArrayList<ByteBuffer>();
        long size = HEADER;
        for (Value value : row.values()) {
            ByteBuffer part = encode(value).flip();
            parts.add(part);
            size += part.remaining();
        }
        // Checked before anything is stored, so the two-byte lengths below can never overflow.
        if (size > Page.MAX_ROW) throw new RowTooLargeException(size);

        var out = ByteBuffer.allocate((int) size);
        out.putLong(row.createdBy()).putLong(row.deletedBy()).putShort((short) parts.size());
        parts.forEach(out::put);
        return out.array();
    }

    private static ByteBuffer encode(Value value) {
        return switch (value) {
            case Value.Null() -> ByteBuffer.allocate(1).put(NULL);
            case Value.Int(long number) -> ByteBuffer.allocate(9).put(INT).putLong(number);
            case Value.Decimal(BigDecimal number) -> decimal(number);
            case Value.Text(String text) -> text(text);
            case Value.Bool(boolean yes) ->
                    ByteBuffer.allocate(2).put(BOOL).put((byte) (yes ? 1 : 0));
            case Value.Date(LocalDate day) ->
                    ByteBuffer.allocate(5).put(DATE).putInt((int) day.toEpochDay());
        };
    }

    /** 12.50 is stored as the whole number 1250 and the scale 2. No binary fractions, no loss. */
    private static ByteBuffer decimal(BigDecimal number) {
        if (number.scale() != (short) number.scale()) {
            throw new IllegalArgumentException("decimal scale out of range: " + number.scale());
        }
        byte[] digits = number.unscaledValue().toByteArray();
        return ByteBuffer.allocate(5 + digits.length)
                .put(DECIMAL)
                .putShort((short) number.scale())
                .putShort((short) digits.length)
                .put(digits);
    }

    private static ByteBuffer text(String text) {
        checkCharacters(text);
        byte[] utf8 = text.getBytes(StandardCharsets.UTF_8);
        return ByteBuffer.allocate(3 + utf8.length)
                .put(TEXT)
                .putShort((short) utf8.length)
                .put(utf8);
    }

    /**
     * Java keeps characters such as emoji as two halves. A half on its own has no UTF-8 form, and
     * getBytes would quietly store a question mark. Checked by hand because the library's own check
     * does not work in the browser build.
     */
    private static void checkCharacters(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (!Character.isSurrogate(c)) continue;
            boolean whole =
                    Character.isHighSurrogate(c)
                            && i + 1 < text.length()
                            && Character.isLowSurrogate(text.charAt(i + 1));
            if (!whole) throw new IllegalArgumentException("text contains half of a character");
            i++;
        }
    }

    static Row decode(ByteBuffer in) {
        long createdBy = in.getLong();
        long deletedBy = in.getLong();
        int count = in.getShort();
        List<Value> values = new ArrayList<>(count);
        for (int i = 0; i < count; i++) values.add(decodeValue(in));
        return new Row(createdBy, deletedBy, values);
    }

    private static Value decodeValue(ByteBuffer in) {
        byte kind = in.get();
        return switch (kind) {
            case NULL -> Value.NULL;
            case INT -> new Value.Int(in.getLong());
            case DECIMAL -> {
                int scale = in.getShort();
                yield new Value.Decimal(new BigDecimal(new BigInteger(bytes(in)), scale));
            }
            case TEXT -> new Value.Text(new String(bytes(in), StandardCharsets.UTF_8));
            case BOOL -> new Value.Bool(in.get() != 0);
            case DATE -> new Value.Date(LocalDate.ofEpochDay(in.getInt()));
            default -> throw new IllegalStateException("unknown kind of value: " + kind);
        };
    }

    private static byte[] bytes(ByteBuffer in) {
        byte[] bytes = new byte[in.getShort()];
        in.get(bytes);
        return bytes;
    }

    static long deletedBy(ByteBuffer row) {
        return row.getLong(DELETED_BY);
    }

    /** Changes only the eight bytes that say who deleted the row, inside the page. */
    static void markDeleted(ByteBuffer row, long transaction) {
        row.putLong(DELETED_BY, transaction);
    }
}
