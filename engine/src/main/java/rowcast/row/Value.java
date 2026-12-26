package rowcast.row;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.Objects;

/** One value in a row. The list of kinds is closed, so the compiler checks that all are handled. */
public sealed interface Value {
    Value NULL = new Null();

    record Null() implements Value {}

    record Int(long value) implements Value {}

    /** Exact, and keeps its trailing zeros: 1.50 stays 1.50. */
    record Decimal(BigDecimal value) implements Value {
        public Decimal {
            Objects.requireNonNull(value);
        }
    }

    record Text(String value) implements Value {
        public Text {
            Objects.requireNonNull(value);
        }

        /**
         * The text as UTF-8. Java keeps characters such as emoji as two halves. A half on its own
         * has no UTF-8 form, and getBytes would quietly store a question mark. Checked by hand
         * because the library's own check does not work in the browser build.
         */
        public byte[] utf8() {
            for (int i = 0; i < value.length(); i++) {
                char c = value.charAt(i);
                if (!Character.isSurrogate(c)) continue;
                boolean whole =
                        Character.isHighSurrogate(c)
                                && i + 1 < value.length()
                                && Character.isLowSurrogate(value.charAt(i + 1));
                if (!whole) {
                    throw new IllegalArgumentException("text contains half of a character");
                }
                i++;
            }
            return value.getBytes(StandardCharsets.UTF_8);
        }
    }

    record Bool(boolean value) implements Value {}

    record Date(LocalDate value) implements Value {
        public Date {
            if (value.getYear() < 1 || value.getYear() > 9999) {
                throw new IllegalArgumentException("year must be 1 to 9999: " + value);
            }
        }
    }
}
