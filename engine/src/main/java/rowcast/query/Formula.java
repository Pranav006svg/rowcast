package rowcast.query;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import rowcast.row.Value;
import rowcast.sql.Expression.Operator;
import rowcast.sql.SyntaxNode.ColumnType;

/**
 * An expression that has been checked: its columns exist, its types fit, and it can be worked out
 * for any row of its table. {@link Binder} makes these from the parser's tree.
 *
 * <p>SQL has three answers to a yes-or-no question: true, false and unknown. Unknown is a null.
 */
sealed interface Formula {
    /** Digits after the point that a division keeps, if its left side does not have more. */
    int DIVISION_DIGITS = 20;

    /** The most digits of a decimal, in all and after the point. Also keeps index keys short. */
    int MAX_DIGITS = 1_000;

    /** What kind of values this gives. Null if only NULL can come out. */
    ColumnType type();

    Value of(List<Value> row);

    List<Formula> children();

    /**
     * Whether working this out can end in an error for some row. Only arithmetic can: everything
     * else that could go wrong was refused before the query started.
     */
    default boolean canFail() {
        if (this instanceof Arithmetic || this instanceof Negate) return true;
        for (Formula child : children()) if (child.canFail()) return true;
        return false;
    }

    /**
     * Whether two formulas are written alike, apart from where they stand: age + 1 after SELECT is
     * the same as age + 1 after GROUP BY. Null is only the same as null.
     */
    static boolean same(Formula a, Formula b) {
        if (a == null || b == null) return a == b;
        if (a.getClass() != b.getClass() || a.children().size() != b.children().size()) {
            return false;
        }
        boolean alike =
                switch (a) {
                    case Constant constant -> constant.equals(b);
                    case Field field -> field.equals(b);
                    case Arithmetic sum -> sum.operator == ((Arithmetic) b).operator;
                    case Compare compare -> compare.operator == ((Compare) b).operator;
                    case IsNull isNull -> isNull.negated == ((IsNull) b).negated;
                    case In in -> in.negated == ((In) b).negated;
                    case Between between -> between.negated == ((Between) b).negated;
                    case ToDecimal same -> true;
                    case Negate same -> true;
                    case And same -> true;
                    case Or same -> true;
                    case Not same -> true;
                };
        for (int i = 0; alike && i < a.children().size(); i++) {
            alike = same(a.children().get(i), b.children().get(i));
        }
        return alike;
    }

    record Constant(Value value, ColumnType type) implements Formula {
        @Override
        public Value of(List<Value> row) {
            return value;
        }

        @Override
        public List<Formula> children() {
            return List.of();
        }
    }

    /** The value in one column of the row. */
    record Field(int column, ColumnType type) implements Formula {
        @Override
        public Value of(List<Value> row) {
            return row.get(column);
        }

        @Override
        public List<Formula> children() {
            return List.of();
        }
    }

    /** An integer that goes into a decimal column. */
    record ToDecimal(Formula number) implements Formula {
        @Override
        public ColumnType type() {
            return ColumnType.DECIMAL;
        }

        @Override
        public Value of(List<Value> row) {
            Value value = number.of(row);
            return isNull(value) ? value : new Value.Decimal(Values.decimal(value));
        }

        @Override
        public List<Formula> children() {
            return List.of(number);
        }
    }

    record Negate(Formula number, ColumnType type, Place place) implements Formula {
        @Override
        public Value of(List<Value> row) {
            return switch (number.of(row)) {
                case Value.Int(long whole) when whole == Long.MIN_VALUE ->
                        throw outOfRange(place, "-(" + whole + ")");
                case Value.Int(long whole) -> new Value.Int(-whole);
                case Value.Decimal(BigDecimal decimal) -> new Value.Decimal(decimal.negate());
                case Value other -> other; // Null.
            };
        }

        @Override
        public List<Formula> children() {
            return List.of(number);
        }
    }

    /** Plus, minus, times, divided by and remainder. Null if one side is null. */
    record Arithmetic(Operator operator, Formula left, Formula right, ColumnType type, Place place)
            implements Formula {
        @Override
        public Value of(List<Value> row) {
            Value a = left.of(row);
            Value b = right.of(row);
            if (isNull(a) || isNull(b)) return Value.NULL;
            return a instanceof Value.Int(long x) && b instanceof Value.Int(long y)
                    ? whole(x, y)
                    : decimal(Values.decimal(a), Values.decimal(b));
        }

        /** Two integers give an integer, also when divided: 7 / 2 is 3. */
        private Value whole(long x, long y) {
            boolean divides = operator == Operator.DIVIDE || operator == Operator.REMAINDER;
            if (divides && y == 0) return Value.NULL;
            try {
                return new Value.Int(
                        switch (operator) {
                            case ADD -> Math.addExact(x, y);
                            case SUBTRACT -> Math.subtractExact(x, y);
                            case MULTIPLY -> Math.multiplyExact(x, y);
                            // Dividing the lowest number by -1 is the only division that overflows.
                            case DIVIDE -> y == -1 ? Math.subtractExact(0, x) : x / y;
                            case REMAINDER -> y == -1 ? 0 : x % y;
                            default -> throw new IllegalStateException("not arithmetic");
                        });
            } catch (ArithmeticException e) {
                throw outOfRange(place, x + " " + operator.symbol + " " + y);
            }
        }

        private Value decimal(BigDecimal x, BigDecimal y) {
            boolean divides = operator == Operator.DIVIDE || operator == Operator.REMAINDER;
            if (divides && y.signum() == 0) return Value.NULL;
            BigDecimal result =
                    switch (operator) {
                        case ADD -> x.add(y);
                        case SUBTRACT -> x.subtract(y);
                        case MULTIPLY -> x.multiply(y);
                        case DIVIDE -> divide(x, y);
                        case REMAINDER -> x.remainder(y);
                        default -> throw new IllegalStateException("not arithmetic");
                    };
            checkDigits(result, place);
            return new Value.Decimal(result);
        }

        @Override
        public List<Formula> children() {
            return List.of(left, right);
        }
    }

    /** Unknown if one side is null: nobody can say whether null is larger than 5. */
    record Compare(Operator operator, Formula left, Formula right) implements Formula {
        @Override
        public ColumnType type() {
            return ColumnType.BOOLEAN;
        }

        @Override
        public Value of(List<Value> row) {
            return compare(operator, left.of(row), right.of(row));
        }

        @Override
        public List<Formula> children() {
            return List.of(left, right);
        }
    }

    /** False if one side is false, whatever the other is. */
    record And(Formula left, Formula right) implements Formula {
        @Override
        public ColumnType type() {
            return ColumnType.BOOLEAN;
        }

        @Override
        public Value of(List<Value> row) {
            Value a = left.of(row);
            return a.equals(Values.FALSE) ? a : and(a, right.of(row));
        }

        @Override
        public List<Formula> children() {
            return List.of(left, right);
        }
    }

    /** True if one side is true, whatever the other is. */
    record Or(Formula left, Formula right) implements Formula {
        @Override
        public ColumnType type() {
            return ColumnType.BOOLEAN;
        }

        @Override
        public Value of(List<Value> row) {
            Value a = left.of(row);
            return a.equals(Values.TRUE) ? a : or(a, right.of(row));
        }

        @Override
        public List<Formula> children() {
            return List.of(left, right);
        }
    }

    record Not(Formula condition) implements Formula {
        @Override
        public ColumnType type() {
            return ColumnType.BOOLEAN;
        }

        @Override
        public Value of(List<Value> row) {
            return not(condition.of(row));
        }

        @Override
        public List<Formula> children() {
            return List.of(condition);
        }
    }

    /** The only question about a null that has a real answer. */
    record IsNull(Formula value, boolean negated) implements Formula {
        @Override
        public ColumnType type() {
            return ColumnType.BOOLEAN;
        }

        @Override
        public Value of(List<Value> row) {
            return Values.truth(isNull(value.of(row)) != negated);
        }

        @Override
        public List<Formula> children() {
            return List.of(value);
        }
    }

    /** a IN (1, 2) means a = 1 OR a = 2. So a null in the list can turn a false into unknown. */
    record In(Formula value, List<Formula> choices, boolean negated) implements Formula {
        @Override
        public ColumnType type() {
            return ColumnType.BOOLEAN;
        }

        @Override
        public Value of(List<Value> row) {
            Value wanted = value.of(row);
            Value found = Values.FALSE;
            for (Formula choice : choices) {
                found = or(found, compare(Operator.EQUAL, wanted, choice.of(row)));
                if (found.equals(Values.TRUE)) break;
            }
            return negated ? not(found) : found;
        }

        @Override
        public List<Formula> children() {
            var all = new ArrayList<>(choices);
            all.add(value);
            return all;
        }
    }

    /**
     * Means a >= low AND a <= high. It is not turned into that, because then a would be worked out
     * twice, and twice again for each one inside it.
     */
    record Between(Formula value, Formula low, Formula high, boolean negated) implements Formula {
        @Override
        public ColumnType type() {
            return ColumnType.BOOLEAN;
        }

        @Override
        public Value of(List<Value> row) {
            Value middle = value.of(row);
            Value inside =
                    and(
                            compare(Operator.GREATER_OR_EQUAL, middle, low.of(row)),
                            compare(Operator.LESS_OR_EQUAL, middle, high.of(row)));
            return negated ? not(inside) : inside;
        }

        @Override
        public List<Formula> children() {
            return List.of(value, low, high);
        }
    }

    // The rules for true, false and unknown

    private static boolean isNull(Value value) {
        return value instanceof Value.Null;
    }

    private static Value and(Value a, Value b) {
        if (a.equals(Values.FALSE) || b.equals(Values.FALSE)) return Values.FALSE;
        return isNull(a) || isNull(b) ? Value.NULL : Values.TRUE;
    }

    private static Value or(Value a, Value b) {
        if (a.equals(Values.TRUE) || b.equals(Values.TRUE)) return Values.TRUE;
        return isNull(a) || isNull(b) ? Value.NULL : Values.FALSE;
    }

    private static Value not(Value a) {
        return isNull(a) ? a : Values.truth(a.equals(Values.FALSE));
    }

    private static Value compare(Operator operator, Value a, Value b) {
        if (isNull(a) || isNull(b)) return Value.NULL;
        int order = Values.compare(a, b);
        return Values.truth(
                switch (operator) {
                    case EQUAL -> order == 0;
                    case NOT_EQUAL -> order != 0;
                    case LESS -> order < 0;
                    case LESS_OR_EQUAL -> order <= 0;
                    case GREATER -> order > 0;
                    case GREATER_OR_EQUAL -> order >= 0;
                    default -> throw new IllegalStateException("not a comparison: " + operator);
                });
    }

    /** 1 / 3.0 is 0.33333333333333333333, and 7.5 / 2 is 3.75 without zeros at the end. */
    static BigDecimal divide(BigDecimal x, BigDecimal y) {
        int scale = Math.max(DIVISION_DIGITS, x.scale());
        BigDecimal result = x.divide(y, scale, RoundingMode.HALF_UP).stripTrailingZeros();
        int least = Math.max(x.scale(), y.scale());
        return result.scale() < least ? result.setScale(least) : result;
    }

    static void checkDigits(BigDecimal number, Place place) {
        if (number.precision() <= MAX_DIGITS && number.scale() <= MAX_DIGITS) return;
        throw place.error("this decimal needs more than " + MAX_DIGITS + " digits");
    }

    private static RuntimeException outOfRange(Place place, String sum) {
        return place.error(sum + " is too large or too small for an INTEGER");
    }
}
