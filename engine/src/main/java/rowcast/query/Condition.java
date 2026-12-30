package rowcast.query;

import java.util.List;
import java.util.stream.Collectors;

/** One of the conditions that WHERE or ON joins with AND, and how it was written. */
record Condition(Formula formula, String text) {
    static String write(List<Condition> conditions) {
        return conditions.stream().map(Condition::text).collect(Collectors.joining(" AND "));
    }
}
