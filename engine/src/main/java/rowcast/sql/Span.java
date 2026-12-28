package rowcast.sql;

/**
 * Where something stands in the SQL text: from the first character up to, but not including, the
 * end. Counted in Java's chars, which are also JavaScript's, so the website can use the numbers as
 * they are.
 */
public record Span(int start, int end) {}
