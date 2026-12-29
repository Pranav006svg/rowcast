package rowcast.sql;

/**
 * SQL that cannot be understood, or that asks for something impossible. The message says what is
 * wrong in plain English and shows the line with a ^ under the character where it went wrong:
 *
 * <pre>
 * Line 1, column 13: expected an operator, a comma or FROM, but found FORM. Did you mean FROM?
 * SELECT name FORM students
 *             ^
 * </pre>
 */
public final class SqlException extends RuntimeException {
    /** How much of a very long line to show on each side of the ^. */
    private static final int BEFORE = 60;

    private static final int AFTER = 30;

    private final String problem;
    private final Span span;

    public SqlException(String sql, Span span, String problem) {
        super(place(sql, span.start()) + ": " + problem + "\n" + picture(sql, span.start()));
        this.problem = problem;
        this.span = span;
    }

    /** What is wrong, without the place and the picture. */
    public String problem() {
        return problem;
    }

    /** The part of the text that is wrong. Empty if something is missing at the end. */
    public Span span() {
        return span;
    }

    /** Such as "Line 2, column 7". Both count from 1, and an emoji counts as one column. */
    static String place(String sql, int position) {
        int line = 1;
        for (int i = 0; i < position; i++) if (endsLine(sql, i)) line++;
        int column = 1 + sql.codePointCount(lineStart(sql, position), position);
        return "Line " + line + ", column " + column;
    }

    private static boolean endsLine(String sql, int i) {
        char c = sql.charAt(i);
        boolean windows = c == '\r' && i + 1 < sql.length() && sql.charAt(i + 1) == '\n';
        return c == '\n' || (c == '\r' && !windows); // In "\r\n" only the second one counts.
    }

    private static int lineStart(String sql, int position) {
        int start = position;
        while (start > 0 && !endsLine(sql, start - 1)) start--;
        return start;
    }

    private static String picture(String sql, int position) {
        int from = lineStart(sql, position);
        int to = position;
        while (to < sql.length() && sql.charAt(to) != '\n' && sql.charAt(to) != '\r') to++;
        String dotsBefore = "";
        String dotsAfter = "";
        if (position - from > BEFORE) {
            from = position - BEFORE;
            if (Character.isLowSurrogate(sql.charAt(from))) from++; // Never show half an emoji.
            dotsBefore = "...";
        }
        if (to - position > AFTER) {
            to = position + AFTER;
            if (Character.isLowSurrogate(sql.charAt(to))) to++;
            dotsAfter = "...";
        }
        var line = new StringBuilder(dotsBefore);
        for (int i = from; i < to; ) {
            int letter = sql.codePointAt(i);
            line.appendCodePoint(canBeShown(letter) ? letter : '\ufffd');
            i += Character.charCount(letter);
        }
        var arrow = new StringBuilder(" ".repeat(dotsBefore.length()));
        for (int i = from; i < position; ) {
            int letter = sql.codePointAt(i);
            arrow.append(letter == '\t' ? "\t" : " ".repeat(width(letter)));
            i += Character.charCount(letter);
        }
        return line.append(dotsAfter).append("\n").append(arrow).append("^").toString();
    }

    /** Not a bell or an escape, and not half an emoji, which cannot even be sent to a screen. */
    private static boolean canBeShown(int letter) {
        boolean half = letter >= Character.MIN_SURROGATE && letter <= Character.MAX_SURROGATE;
        return !half && (letter >= ' ' || letter == '\t');
    }

    /**
     * How many columns a character takes where all letters are equally wide. An accent that sits on
     * the letter before it takes none; emoji and Chinese, Japanese and Korean letters take two.
     * Fonts differ, so for exact work use the span.
     */
    private static int width(int letter) {
        if (letter < 0x300) return 1;
        int type = Character.getType(letter);
        if (type == Character.NON_SPACING_MARK || type == Character.ENCLOSING_MARK) return 0;
        boolean wide =
                (letter >= 0x1100 && letter <= 0x115f)
                        || (letter >= 0x2e80 && letter <= 0xa4cf)
                        || (letter >= 0xac00 && letter <= 0xd7a3)
                        || (letter >= 0xff00 && letter <= 0xff60)
                        || letter >= 0x1f300;
        return wide ? 2 : 1;
    }
}
