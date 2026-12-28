package rowcast.sql;

/**
 * One word, number or sign of a statement. The value is what it means: a keyword in capitals, a
 * name or text without its quotes. The span shows how it was written.
 */
public record Token(Kind kind, String value, Span span) {
    public enum Kind {
        KEYWORD,
        NAME,
        NUMBER,
        TEXT,
        SYMBOL,
        /** Comes after the last real token and stands directly behind it. */
        END
    }

    /**
     * Whether this is the given keyword or sign. The text 'SELECT' and the name "select" are not.
     */
    boolean is(String keywordOrSymbol) {
        return (kind == Kind.KEYWORD || kind == Kind.SYMBOL) && value.equals(keywordOrSymbol);
    }
}
