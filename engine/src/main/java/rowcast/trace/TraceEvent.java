package rowcast.trace;

/** One thing the engine did. The website draws these, so they only ever describe real work. */
public sealed interface TraceEvent {
    record PageRead(int page) implements TraceEvent {}

    record PageWrite(int page) implements TraceEvent {}

    /** A new row version of this many bytes was stored by this transaction. */
    record RowInsert(int page, int slot, int bytes, long transaction) implements TraceEvent {}

    /** The row was marked as deleted by this transaction. Its bytes are still in the page. */
    record RowDelete(int page, int slot, long transaction) implements TraceEvent {}
}
