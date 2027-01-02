package rowcast.browser;

/**
 * Random numbers that are the same everywhere for the same seed. Java's own class promises that
 * too, but in the browser it is another class with other numbers, and then visitors would get
 * another library than the tests. This is the formula from the documentation of {@code
 * java.util.Random}.
 */
final class Dice {
    private long state;

    Dice(long seed) {
        state = (seed ^ 0x5DEECE66DL) & ((1L << 48) - 1);
    }

    /** A number from 0 up to, but not including, the end. */
    int below(int end) {
        if ((end & -end) == end) return (int) (end * (long) next() >> 31);
        int number;
        int result;
        do { // Skips the last, incomplete round of numbers, where the low ones would come more
            // often.
            number = next();
            result = number % end;
        } while (number - result + (end - 1) < 0);
        return result;
    }

    private int next() {
        state = (state * 0x5DEECE66DL + 0xBL) & ((1L << 48) - 1);
        return (int) (state >>> 17);
    }
}
