package rowcast.browser;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import rowcast.trace.TraceEvent;

/**
 * An event taken apart: its kind, and its parts with their names. Java can find these out by
 * itself, but not in the browser. So they are written down here. A new kind of event does not
 * compile until it is added, and a test compares every name with the event.
 */
record EventParts(String kind, List<String> names, List<Object> values) {
    static EventParts of(TraceEvent event) {
        return switch (event) {
            case TraceEvent.SqlToken e ->
                    new EventParts(
                            "SqlToken",
                            List.of("kind", "value", "start", "end"),
                            Arrays.asList(e.kind(), e.value(), e.start(), e.end()));
            case TraceEvent.SqlNode e ->
                    new EventParts(
                            "SqlNode",
                            List.of("label", "start", "end"),
                            Arrays.asList(e.label(), e.start(), e.end()));
            case TraceEvent.PlanStep e ->
                    new EventParts(
                            "PlanStep",
                            List.of("step", "below", "kind", "table", "tree", "label", "parts"),
                            Arrays.asList(
                                    e.step(), e.below(), e.kind(), e.table(), e.tree(), e.label(),
                                    e.parts()));
            case TraceEvent.RowAsked e ->
                    new EventParts("RowAsked", List.of("step"), Arrays.asList(e.step()));
            case TraceEvent.ConditionTested e ->
                    new EventParts(
                            "ConditionTested",
                            List.of("step", "condition", "answer"),
                            Arrays.asList(e.step(), e.condition(), e.answer()));
            case TraceEvent.RowGiven e ->
                    new EventParts(
                            "RowGiven",
                            List.of("step", "values"),
                            Arrays.asList(e.step(), e.values()));
            case TraceEvent.RowsEnded e ->
                    new EventParts("RowsEnded", List.of("step"), Arrays.asList(e.step()));
            case TraceEvent.JoinChosen e ->
                    new EventParts(
                            "JoinChosen",
                            List.of("step", "method", "why"),
                            Arrays.asList(e.step(), e.method(), e.why()));
            case TraceEvent.HashStored e ->
                    new EventParts(
                            "HashStored",
                            List.of("step", "key", "rows"),
                            Arrays.asList(e.step(), e.key(), e.rows()));
            case TraceEvent.HashSearched e ->
                    new EventParts(
                            "HashSearched",
                            List.of("step", "key", "rows"),
                            Arrays.asList(e.step(), e.key(), e.rows()));
            case TraceEvent.IndexSearched e ->
                    new EventParts(
                            "IndexSearched",
                            List.of("step", "key"),
                            Arrays.asList(e.step(), e.key()));
            case TraceEvent.RowGrouped e ->
                    new EventParts(
                            "RowGrouped",
                            List.of("step", "keys", "isNew"),
                            Arrays.asList(e.step(), e.keys(), e.isNew()));
            case TraceEvent.StepRestarted e ->
                    new EventParts("StepRestarted", List.of("step"), Arrays.asList(e.step()));
            case TraceEvent.JoinAlone e ->
                    new EventParts(
                            "JoinAlone",
                            List.of("step", "kept"),
                            Arrays.asList(e.step(), e.kept()));
            case TraceEvent.PageRead e ->
                    new EventParts("PageRead", List.of("page"), Arrays.asList(e.page()));
            case TraceEvent.PageWrite e ->
                    new EventParts("PageWrite", List.of("page"), Arrays.asList(e.page()));
            case TraceEvent.PoolHit e ->
                    new EventParts(
                            "PoolHit",
                            List.of("page", "frame"),
                            Arrays.asList(e.page(), e.frame()));
            case TraceEvent.PoolMiss e ->
                    new EventParts(
                            "PoolMiss",
                            List.of("page", "frame"),
                            Arrays.asList(e.page(), e.frame()));
            case TraceEvent.PoolNew e ->
                    new EventParts(
                            "PoolNew",
                            List.of("page", "frame"),
                            Arrays.asList(e.page(), e.frame()));
            case TraceEvent.PoolEvict e ->
                    new EventParts(
                            "PoolEvict",
                            List.of("page", "frame"),
                            Arrays.asList(e.page(), e.frame()));
            case TraceEvent.PoolWriteBack e ->
                    new EventParts(
                            "PoolWriteBack",
                            List.of("page", "frame", "reason"),
                            Arrays.asList(e.page(), e.frame(), e.reason()));
            case TraceEvent.PageTaken e ->
                    new EventParts(
                            "PageTaken",
                            List.of("page", "owner", "reused"),
                            Arrays.asList(e.page(), e.owner(), e.reused()));
            case TraceEvent.PageFreed e ->
                    new EventParts("PageFreed", List.of("page"), Arrays.asList(e.page()));
            case TraceEvent.RowInsert e ->
                    new EventParts(
                            "RowInsert",
                            List.of("page", "slot", "bytes", "transaction"),
                            Arrays.asList(e.page(), e.slot(), e.bytes(), e.transaction()));
            case TraceEvent.RowDelete e ->
                    new EventParts(
                            "RowDelete",
                            List.of("page", "slot", "transaction"),
                            Arrays.asList(e.page(), e.slot(), e.transaction()));
            case TraceEvent.TreeVisit e ->
                    new EventParts(
                            "TreeVisit",
                            List.of("tree", "page", "level"),
                            Arrays.asList(e.tree(), e.page(), e.level()));
            case TraceEvent.TreeInsert e ->
                    new EventParts(
                            "TreeInsert",
                            List.of("tree", "page", "position", "key"),
                            Arrays.asList(e.tree(), e.page(), e.position(), e.key()));
            case TraceEvent.TreeDelete e ->
                    new EventParts(
                            "TreeDelete",
                            List.of("tree", "page", "position", "key"),
                            Arrays.asList(e.tree(), e.page(), e.position(), e.key()));
            case TraceEvent.TreeSplit e ->
                    new EventParts(
                            "TreeSplit",
                            List.of("tree", "page", "left", "right", "separator"),
                            Arrays.asList(e.tree(), e.page(), e.left(), e.right(), e.separator()));
            case TraceEvent.TreeBorrow e ->
                    new EventParts(
                            "TreeBorrow",
                            List.of("tree", "from", "to", "keys", "separator"),
                            Arrays.asList(e.tree(), e.from(), e.to(), e.keys(), e.separator()));
            case TraceEvent.TreeMerge e ->
                    new EventParts(
                            "TreeMerge",
                            List.of("tree", "kept", "freed"),
                            Arrays.asList(e.tree(), e.kept(), e.freed()));
            case TraceEvent.TreeShrink e ->
                    new EventParts(
                            "TreeShrink",
                            List.of("tree", "freed", "level"),
                            Arrays.asList(e.tree(), e.freed(), e.level()));
            case TraceEvent.TreeNode e ->
                    new EventParts(
                            "TreeNode",
                            List.of("tree", "page", "level", "keys", "children", "next"),
                            Arrays.asList(
                                    e.tree(),
                                    e.page(),
                                    e.level(),
                                    e.keys(),
                                    e.children(),
                                    e.next()));
        };
    }

    Map<String, Object> named() {
        var all = new LinkedHashMap<String, Object>();
        for (int i = 0; i < names.size(); i++) all.put(names.get(i), values.get(i));
        return all;
    }
}
