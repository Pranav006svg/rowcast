package rowcast.sql;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import rowcast.sql.Token.Kind;

/**
 * Cuts SQL text into tokens, one at a time. It knows how words, numbers and quotes are written, and
 * nothing about their order.
 */
public final class Tokenizer {
    /** Words that cannot be used as names, unless they are written in double quotes. */
    static final Set<String> KEYWORDS =
            Set.of(
                    "AND", "AS", "ASC", "BETWEEN", "BY", "CREATE", "DELETE", "DESC", "FALSE",
                    "FROM", "GROUP", "HAVING", "IN", "INDEX", "INNER", "INSERT", "INTO", "IS",
                    "JOIN", "KEY", "LEFT", "LIMIT", "NOT", "NULL", "ON", "OR", "ORDER", "OUTER",
                    "PRIMARY", "SELECT", "SET", "TABLE", "TRUE", "UPDATE", "VALUES", "WHERE");

    /** Reading a number takes longer the more digits it has, much longer for a million. */
    private static final int MAX_DIGITS = 1_000;

    private final String sql;
    private int at;
    private int endOfLast;

    Tokenizer(String sql) {
        this.sql = sql;
    }

    /** All tokens of a text, for colouring it in an editor. The last one is the end. */
    public static List<Token> tokens(String sql) {
        var tokenizer = new Tokenizer(sql);
        var tokens = new ArrayList<Token>();
        do tokens.add(tokenizer.next());
        while (tokens.getLast().kind() != Kind.END);
        return tokens;
    }

    Token next() {
        skipSpaceAndComments();
        if (at == sql.length()) return new Token(Kind.END, "", new Span(endOfLast, endOfLast));
        char c = sql.charAt(at);
        Token token;
        if (isDigit(at) || (c == '.' && isDigit(at + 1))) token = number();
        else if (c == '\'') token = text();
        else if (c == '"') token = quotedName();
        else if (isNamePart(c)) token = word();
        else token = symbol();
        endOfLast = token.span().end();
        return token;
    }

    /** Whether these signs come next, before anything else. Reads nothing. */
    boolean followedBy(String signs) {
        int here = at;
        boolean found = true;
        for (int i = 0; found && i < signs.length(); i++) {
            skipSpaceAndComments();
            found = at < sql.length() && sql.charAt(at++) == signs.charAt(i);
        }
        at = here;
        return found;
    }

    /** A comment starts with two minus signs and a space, as in MySQL. So 5--3 is still 8. */
    private void skipSpaceAndComments() {
        while (at < sql.length()) {
            if (isSpace(sql.charAt(at))) {
                at++;
            } else if (sql.startsWith("--", at)
                    && (at + 2 == sql.length() || isSpace(sql.charAt(at + 2)))) {
                while (at < sql.length() && sql.charAt(at) != '\n' && sql.charAt(at) != '\r') at++;
            } else {
                return;
            }
        }
    }

    private Token word() {
        int start = at;
        while (at < sql.length() && isNamePart(sql.charAt(at))) {
            checkWholeCharacter();
            at++;
        }
        String word = sql.substring(start, at);
        String capitals = capitals(word);
        boolean keyword = KEYWORDS.contains(capitals);
        return new Token(
                keyword ? Kind.KEYWORD : Kind.NAME, keyword ? capitals : word, spanFrom(start));
    }

    private Token text() {
        int start = at;
        String content = quoted('\'', "text");
        return new Token(Kind.TEXT, content, spanFrom(start));
    }

    private Token quotedName() {
        int start = at;
        String name = quoted('"', "name");
        if (name.isEmpty()) throw error(spanFrom(start), "a name cannot be empty");
        return new Token(Kind.NAME, name, spanFrom(start));
    }

    /** Reads up to the closing quote. Two quotes in a row stand for one: 'it''s'. */
    private String quoted(char quote, String what) {
        int start = at++;
        var content = new StringBuilder();
        while (at < sql.length()) {
            char c = sql.charAt(at);
            if (c == quote) {
                at++;
                if (at == sql.length() || sql.charAt(at) != quote) return content.toString();
            } else {
                checkWholeCharacter();
            }
            content.append(c);
            at++;
        }
        throw error(new Span(start, start + 1), "this " + what + " has no closing " + quote);
    }

    private Token number() {
        int start = at;
        skipDigits();
        if (at < sql.length() && sql.charAt(at) == '.') {
            at++;
            if (!isDigit(at)) throw error(here(), "expected a digit after the decimal point");
            skipDigits();
        }
        if (at < sql.length() && isNamePart(sql.charAt(at))) {
            throw error(here(), "a number cannot go on with a letter");
        }
        if (at - start > MAX_DIGITS) {
            throw error(spanFrom(start), "a number can have at most " + MAX_DIGITS + " digits");
        }
        return new Token(Kind.NUMBER, sql.substring(start, at), spanFrom(start));
    }

    private void skipDigits() {
        while (isDigit(at)) at++;
    }

    private Token symbol() {
        int start = at;
        String two = sql.substring(at, Math.min(at + 2, sql.length()));
        if (Set.of("<=", ">=", "<>", "!=").contains(two)) {
            at += 2;
            return new Token(Kind.SYMBOL, two.equals("!=") ? "<>" : two, spanFrom(start));
        }
        char c = sql.charAt(at);
        if ("(),;*+-/%=<>.".indexOf(c) < 0) throw error(here(), unknown(c));
        at++;
        return new Token(Kind.SYMBOL, String.valueOf(c), spanFrom(start));
    }

    private static String unknown(char c) {
        if (c == '`') return "names with special characters go in double quotes: \"my table\"";
        if (isCurlyQuote(c)) return "this is a curly quote. Text needs straight ones: 'Chennai'";
        if (Character.isISOControl(c)) return "SQL does not use this invisible character";
        return "SQL does not use the character " + c + " here";
    }

    private void checkWholeCharacter() {
        char c = sql.charAt(at);
        if (!Character.isSurrogate(c)) return;
        boolean first = Character.isHighSurrogate(c);
        int other = first ? at + 1 : at - 1;
        boolean whole =
                other >= 0
                        && other < sql.length()
                        && Character.isSurrogatePair(
                                sql.charAt(Math.min(at, other)), sql.charAt(Math.max(at, other)));
        if (!whole) throw error(here(), "this is only half of a character");
    }

    private Span here() {
        return new Span(at, Math.min(at + 1, sql.length()));
    }

    private Span spanFrom(int start) {
        return new Span(start, at);
    }

    private SqlException error(Span span, String problem) {
        return new SqlException(sql, span, problem);
    }

    // Kinds of characters

    private boolean isDigit(int index) {
        return index < sql.length() && isDigit(sql.charAt(index));
    }

    private static boolean isDigit(char c) {
        return c >= '0' && c <= '9';
    }

    /** Includes the space that websites and Word use, which looks the same as a normal one. */
    private static boolean isSpace(char c) {
        if (c < 0x80) return c == ' ' || (c >= '\t' && c <= '\r');
        return Character.isSpaceChar(c) || c == '\u200b' || c == '\ufeff';
    }

    private static boolean isCurlyQuote(char c) {
        return c >= '\u2018' && c <= '\u201f';
    }

    /** Letters of every language, so a column may be called பெயர். */
    private static boolean isNamePart(char c) {
        if (c >= 0x80) return !isSpace(c) && !isCurlyQuote(c) && !Character.isISOControl(c);
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || c == '_' || isDigit(c);
    }

    /** Whether a name can be written without quotes and is read as the same name again. */
    static boolean isPlainName(String name) {
        if (name.isEmpty() || isDigit(name.charAt(0))) return false;
        for (int i = 0; i < name.length(); i++) if (!isNamePart(name.charAt(i))) return false;
        return !KEYWORDS.contains(capitals(name));
    }

    /** Only a to z. Java's own method also turns some foreign letters into an S or a K. */
    public static String capitals(String word) {
        var out = new StringBuilder(word);
        for (int i = 0; i < word.length(); i++) {
            char c = word.charAt(i);
            if (c >= 'a' && c <= 'z') out.setCharAt(i, (char) (c - 'a' + 'A'));
        }
        return out.toString();
    }
}
