package rowcast.row;

import java.math.BigDecimal;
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
