package rowcast.sql;

/** How characters look on a screen where all letters are equally wide. */
public final class Letters {
    private Letters() {}

    /**
     * Not a bell or an escape, which are commands to a terminal. Not a mark that ends the line or
     * turns the text around it. And not half an emoji, which cannot even be sent to a screen.
     */
    public static boolean canBeShown(int letter) {
        boolean half = letter >= Character.MIN_SURROGATE && letter <= Character.MAX_SURROGATE;
        boolean turnsText =
                (letter >= 0x202a && letter <= 0x202e) || (letter >= 0x2066 && letter <= 0x2069);
        boolean endsLine = letter == 0x2028 || letter == 0x2029;
        if (half || turnsText || endsLine) return false;
        return letter == '\t' || !Character.isISOControl(letter);
    }

    /** The text with a question mark in a box for each character that cannot be shown. */
    public static String shown(String text) {
        var shown = new StringBuilder();
        text.codePoints()
                .map(letter -> canBeShown(letter) ? letter : '\ufffd')
                .forEach(shown::appendCodePoint);
        return shown.toString();
    }

    /**
     * How many columns a character takes. An accent that sits on the letter before it takes none;
     * emoji and Chinese, Japanese and Korean letters take two. Fonts differ, so for exact work use
     * the span.
     */
    public static int width(int letter) {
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

    public static int width(String text) {
        return text.codePoints().map(Letters::width).sum();
    }
}
