package rowcast.query;

import java.util.List;
import java.util.stream.Collectors;
import rowcast.sql.Span;

/** One of the conditions that WHERE or ON joins with AND, how it was written and where. */
record Condition(Formula formula, String text, Span span) {
    static List<Span> spans(List<Condition> conditions) {
        return conditions.stream().map(Condition::span).toList();
    }

    static String write(List<Condition> conditions) {
        return conditions.stream().map(Condition::text).collect(Collectors.joining(" AND "));
    }
}
