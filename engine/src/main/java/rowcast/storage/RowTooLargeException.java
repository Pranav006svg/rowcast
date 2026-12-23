package rowcast.storage;

/** A row that could not fit even in an empty page. Rows are never split across pages. */
public final class RowTooLargeException extends RuntimeException {
    public RowTooLargeException(long size) {
        super("row needs " + size + " bytes, but a page can hold at most " + Page.MAX_ROW);
    }
}
