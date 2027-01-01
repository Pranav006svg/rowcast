package rowcast.trace;

import java.util.List;
import rowcast.sql.Span;

/** One thing the engine did. The website draws these, so they only ever describe real work. */
public sealed interface TraceEvent {
    // Events of the SQL parser. Start and end are places in the text, as in Span.

    /** The parser read the next word, number or sign. */
    record SqlToken(String kind, String value, int start, int end) implements TraceEvent {}

    /** A part of the tree is finished. All parts below it were finished before. */
    record SqlNode(String label, int start, int end) implements TraceEvent {}

    // Events of a running query. Its steps are numbered from 0, and the last one is the top.

    /**
     * The query has this step. It gets its rows from the steps below: one, or two for a join, first
     * the left and then the right side. None means that it reads a table.
     *
     * <p>Table is the one it reads or, for a join, adds. Tree is the root page of the index it
     * searches. They are null and 0 for other steps. Parts are the places in the SQL that the step
     * comes from, in order. There is always at least one.
     */
    record PlanStep(
            int step,
            List<Integer> below,
            Kind kind,
            String table,
            int tree,
            String label,
            List<Span> parts)
            implements TraceEvent {
        public enum Kind {
            SCAN,
            INDEX,
            JOIN,
            FILTER,
            GROUP,
            HAVING,
            SORT,
            COLUMNS,
            LIMIT
        }
    }

    /** Someone asked this step for its next row. */
    record RowAsked(int step) implements TraceEvent {}

    /** A filter looked at one of its conditions: TRUE, FALSE or UNKNOWN. */
    record ConditionTested(int step, String condition, String answer) implements TraceEvent {}

    /** The step gave a row to whoever asked. Its values are written as in SQL. */
    record RowGiven(int step, List<String> values) implements TraceEvent {}

    /** The step was asked and has no more rows. */
    record RowsEnded(int step) implements TraceEvent {}

    /** How this join will be done, and why. */
    record JoinChosen(int step, String method, String why) implements TraceEvent {}

    /**
     * A hash join stored a row of its right table under this key, where this many rows are now. 0
     * means that it was thrown away, because its key has a null.
     */
    record HashStored(int step, List<String> key, int rows) implements TraceEvent {}

    /** A hash join looked for the partners of its left row, and this many rows have the key. */
    record HashSearched(int step, List<String> key, int rows) implements TraceEvent {}

    /** A step that reads through an index was told to look for this value. */
    record IndexSearched(int step, String key) implements TraceEvent {}

    /** A row went into the group with these keys, which may have just been made. */
    record RowGrouped(int step, List<String> keys, boolean isNew) implements TraceEvent {}

    /** The step was told to begin again. A nested loop does this for each row on its left. */
    record StepRestarted(int step) implements TraceEvent {}

    /** The join found no partner for its left row. It is kept with nulls, or it is dropped. */
    record JoinAlone(int step, boolean kept) implements TraceEvent {}

    record PageRead(int page) implements TraceEvent {}

    record PageWrite(int page) implements TraceEvent {}

    /** The page was already in this frame of the buffer pool, so storage was not touched. */
    record PoolHit(int page, int frame) implements TraceEvent {}

    /** The page was not in memory. It will be read into this frame. */
    record PoolMiss(int page, int frame) implements TraceEvent {}

    /** An empty page was added to storage and put in this frame, so there was nothing to read. */
    record PoolNew(int page, int frame) implements TraceEvent {}

    /** The page left memory to make room. If it had changes, they were written back before this. */
    record PoolEvict(int page, int frame) implements TraceEvent {}

    /** A changed page is about to be written to storage. */
    record PoolWriteBack(int page, int frame, Reason reason) implements TraceEvent {
        public enum Reason {
            EVICTION,
            FLUSH,
            CLOSE
        }
    }

    /** A table or tree got this page: a free one, or a new one at the end of the file. */
    record PageTaken(int page, int owner, boolean reused) implements TraceEvent {}

    /** The page has no owner any more and waits in the list of free pages. */
    record PageFreed(int page) implements TraceEvent {}

    /** A new row version of this many bytes was stored by this transaction. */
    record RowInsert(int page, int slot, int bytes, long transaction) implements TraceEvent {}

    /** The row was marked as deleted by this transaction. Its bytes are still in the page. */
    record RowDelete(int page, int slot, long transaction) implements TraceEvent {}

    // Events of a B+ tree. "tree" is the number of its root page. Level 0 is the leaves.

    /** A search came to this node. */
    record TreeVisit(int tree, int page, int level) implements TraceEvent {}

    /** A key was put into a leaf that had room, at this position. */
    record TreeInsert(int tree, int page, int position, String key) implements TraceEvent {}

    /** A key was taken out of a leaf. */
    record TreeDelete(int tree, int page, int position, String key) implements TraceEvent {}

    /**
     * A node was too full and becomes two. Usually the left one keeps the page. The root keeps its
     * page number by becoming the parent of two new pages, so then the left one is new as well.
     */
    record TreeSplit(int tree, int page, int left, int right, String separator)
            implements TraceEvent {}

    /** A node was too empty and gets this many keys from its neighbour, which stays full enough. */
    record TreeBorrow(int tree, int from, int to, int keys, String separator)
            implements TraceEvent {}

    /** A node and its neighbour fit into one page. The other page is freed. */
    record TreeMerge(int tree, int kept, int freed) implements TraceEvent {}

    /** The root had only one child left and took over its contents, so the tree is less high. */
    record TreeShrink(int tree, int freed, int level) implements TraceEvent {}

    /**
     * The whole contents of a node after it was rewritten. There is one more child than keys, or no
     * children in a leaf. Next is the leaf to the right, or 0.
     */
    record TreeNode(
            int tree, int page, int level, List<String> keys, List<Integer> children, int next)
            implements TraceEvent {}
}
