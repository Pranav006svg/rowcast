package rowcast.sql;

/** How characters look on a screen where all letters are equally wide. */
public final class Letters {
    private Letters() {}

    /** Not a bell or an escape, and not half an emoji, which cannot even be sent to a screen. */
    public static boolean canBeShown(int letter) {
        boolean half = letter >= Character.MIN_SURROGATE && letter <= Character.MAX_SURROGATE;
        return !half && (letter >= ' ' || letter == '\t');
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
