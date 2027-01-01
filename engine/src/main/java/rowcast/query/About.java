package rowcast.query;

import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import rowcast.sql.Span;
import rowcast.trace.TraceEvent.PlanStep.Kind;

/**
 * What a step says about itself: what it does, in words and as a kind, and which parts of the SQL
 * it comes from. Only for people who watch the query. Nothing here changes how it runs.
 */
record About(Kind kind, String table, int tree, String label, List<Span> parts) {
    About {
        parts = parts.stream().distinct().sorted(Comparator.comparingInt(Span::start)).toList();
    }

    static About step(Kind kind, String label, Collection<Span> parts) {
        return new About(kind, null, 0, label, List.copyOf(parts));
    }
}
