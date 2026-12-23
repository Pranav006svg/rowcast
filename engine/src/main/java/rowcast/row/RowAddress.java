package rowcast.row;

/** Where a row is: its page, and its slot in that page. Stays the same when the row moves there. */
public record RowAddress(int page, int slot) {}
