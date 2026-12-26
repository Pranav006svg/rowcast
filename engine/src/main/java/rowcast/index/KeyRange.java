package rowcast.index;

import rowcast.row.Value;

/**
 * The keys a scan should return. A missing bound means no limit on that side. Nulls sort before
 * everything else, so "less than 5" in SQL must start after {@link Value#NULL}, not have no start.
 */
public record KeyRange(Value low, boolean lowIncluded, Value high, boolean highIncluded) {
    public static KeyRange all() {
        return new KeyRange(null, false, null, false);
    }

    public static KeyRange exactly(Value key) {
        return between(key, key);
    }

    /** Both ends included, like BETWEEN in SQL. */
    public static KeyRange between(Value low, Value high) {
        return new KeyRange(low, true, high, true);
    }

    /** A position just before the first entry of the range. No row has the addresses used here. */
    byte[] start() {
        if (low == null) return Entry.of(new byte[0], Entry.FIRST);
        return Entry.of(KeyFormat.encode(low), lowIncluded ? Entry.FIRST : Entry.LAST);
    }

    /** A position just after the last entry of the range, or null if there is no end. */
    byte[] end() {
        if (high == null) return null;
        return Entry.of(KeyFormat.encode(high), highIncluded ? Entry.LAST : Entry.FIRST);
    }
}
