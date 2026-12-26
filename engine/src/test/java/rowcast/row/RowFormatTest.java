package rowcast.row;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import rowcast.storage.Page;
import rowcast.storage.RowTooLargeException;

class RowFormatTest {
    private static void survives(Value... values) {
        var row = new Row(Long.MAX_VALUE, 7, List.of(values));
        assertEquals(row, RowFormat.decode(ByteBuffer.wrap(RowFormat.encode(row))));
    }

    @ParameterizedTest
    @ValueSource(longs = {0, 1, -1, 255, 256, Long.MIN_VALUE, Long.MAX_VALUE})
    void integers(long value) {
        survives(new Value.Int(value));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "0",
                "0.00",
                "1.5",
                "1.50",
                "-0.01",
                "127",
                "128",
                "-128",
                "-129",
                "1E+20",
                "1E-20",
                "99999999999999999999999999999999999999.99"
            })
    void decimalsKeepTheirExactValueAndTrailingZeros(String value) {
        survives(new Value.Decimal(new BigDecimal(value)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "Chennai", "a\0b", "it's", "é", "சென்னை", "🚆"})
    void texts(String value) {
        survives(new Value.Text(value));
    }

    @ParameterizedTest
    @ValueSource(strings = {"0001-01-01", "1969-12-31", "1970-01-01", "2028-02-29", "9999-12-31"})
    void dates(String value) {
        survives(new Value.Date(LocalDate.parse(value)));
    }

    @Test
    void booleansNullsAndEmptyRows() {
        survives(new Value.Bool(true), Value.NULL, new Value.Bool(false), Value.NULL);
        survives();
    }

    @Test
    void valuesThatCannotBeStoredExactlyAreErrors() {
        for (Value value :
                List.of(
                        new Value.Text("broken \ud83d"),
                        new Value.Text("\ud83d broken"),
                        new Value.Text("\ude86"),
                        new Value.Text("\ud83d\ud83d\ude86"),
                        new Value.Decimal(new BigDecimal("1E+99999")))) {
            assertThrows(IllegalArgumentException.class, () -> survives(value));
        }
        assertThrows(
                IllegalArgumentException.class, () -> new Value.Date(LocalDate.of(10000, 1, 1)));
    }

    @Test
    void aRowMayFillAPageButNotExceedIt() {
        int room = Page.MAX_ROW - 18 - 3;
        survives(new Value.Text("x".repeat(room)));
        var error =
                assertThrows(
                        RowTooLargeException.class,
                        () -> survives(new Value.Text("x".repeat(room + 1))));
        assertEquals("row needs 4057 bytes, but a page can hold at most 4056", error.getMessage());
        // Longer than a two-byte length can hold.
        assertThrows(
                RowTooLargeException.class, () -> survives(new Value.Text("x".repeat(70_000))));
    }
}
