package rowcast.query;

import java.util.List;
import rowcast.trace.TraceEvent;

/** What most tests want to know about a step. The rest is for {@link StepPartsTest}. */
record Planned(int step, List<Integer> below, String label) {
    static List<Planned> of(List<TraceEvent> events) {
        return StepPartsTest.plan(events).stream()
                .map(step -> new Planned(step.step(), step.below(), step.label()))
                .toList();
    }
}
