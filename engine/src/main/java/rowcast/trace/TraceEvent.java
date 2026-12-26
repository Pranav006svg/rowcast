package rowcast.trace;

/** One thing the engine did. The website draws these, so they only ever describe real work. */
public sealed interface TraceEvent {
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
}
