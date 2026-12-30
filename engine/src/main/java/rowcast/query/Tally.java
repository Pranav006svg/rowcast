package rowcast.query;

import java.math.BigDecimal;
import java.math.BigInteger;
import rowcast.row.Value;
import rowcast.sql.SyntaxNode.ColumnType;

/**
 * Works out one function for one group, row by row, without keeping the rows.
 *
 * <p>The result must not depend on the order of the rows, because that depends on how they were
 * joined. So a sum may leave the range of an INTEGER on the way, as in 9223372036854775807 + 1 - 1.
 * Only the end has to fit.
 */
final class Tally {
    private final Aggregate aggregate;
    private long count;
    private long small; // The sum of integers, as long as it fits.
    private BigInteger large = BigInteger.ZERO; // What did not fit into small.
    private BigDecimal decimals = BigDecimal.ZERO;
    private Value best; // The lowest or highest so far, or null.

    Tally(Aggregate aggregate) {
        this.aggregate = aggregate;
    }

    void add(Value value) {
        if (value instanceof Value.Null) return; // Every function skips nulls.
        count++;
        switch (aggregate.function()) {
            case COUNT -> {}
            case SUM, AVG -> {
                if (value instanceof Value.Int(long number)) add(number);
                else decimals = decimals.add(Values.decimal(value));
            }
            case MIN -> choose(value, -1);
            case MAX -> choose(value, 1);
        }
    }

    /** For COUNT(*), which does not look at any value. */
    void addRow() {
        count++;
    }

    private void add(long number) {
        long sum = small + number;
        boolean tooLarge = ((small ^ sum) & (number ^ sum)) < 0; // Both had the other sign.
        if (tooLarge) large = large.add(BigInteger.valueOf(small));
        small = tooLarge ? number : sum;
    }

    private void choose(Value value, int wanted) {
        int order = best == null ? wanted : Integer.signum(Values.compare(value, best));
        if (order == wanted) best = value;
        else if (order == 0) best = Values.shorter(best, value);
    }

    /** An empty group has a count of 0. Everything else about it is unknown. */
    Value result() {
        return switch (aggregate.function()) {
            case COUNT -> new Value.Int(count);
            case MIN, MAX -> best == null ? Value.NULL : best;
            case SUM -> count == 0 ? Value.NULL : sum();
            case AVG ->
                    count == 0
                            ? Value.NULL
                            : decimal(Formula.divide(total(), BigDecimal.valueOf(count)));
        };
    }

    private Value sum() {
        if (aggregate.type() == ColumnType.DECIMAL) return decimal(total());
        BigInteger sum = large.add(BigInteger.valueOf(small));
        if (sum.bitLength() < Long.SIZE) return new Value.Int(sum.longValue());
        throw aggregate
                .place()
                .error("this sum is " + sum + ", which is too large or too small for an INTEGER");
    }

    private BigDecimal total() {
        BigDecimal integers = new BigDecimal(large.add(BigInteger.valueOf(small)));
        return integers.signum() == 0 ? decimals : decimals.add(integers);
    }

    private Value decimal(BigDecimal number) {
        Formula.checkDigits(number, aggregate.place());
        return new Value.Decimal(number);
    }
}
