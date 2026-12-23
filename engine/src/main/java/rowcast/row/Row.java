package rowcast.row;

import java.util.List;

/**
 * One version of a row: its values, the transaction that created it and the one that deleted it.
 * Transactions are numbered from 1, so a deletedBy of 0 means nobody has.
 */
public record Row(long createdBy, long deletedBy, List<Value> values) {
    public Row {
        values = List.copyOf(values);
    }
}
