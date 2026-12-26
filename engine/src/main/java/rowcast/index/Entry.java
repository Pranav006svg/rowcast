package rowcast.index;

import java.nio.ByteBuffer;
import java.util.Arrays;
import rowcast.row.RowAddress;

/**
 * How a tree stores one key: the key's bytes, then the address of its row. In a node above the
 * leaves, the number of a child page follows.
 *
 * <pre>
 * key   row's page: 4   row's slot: 2   (child page: 4)
 * </pre>
 *
 * <p>The address is part of the order. Rows with the same key therefore still have a fixed order,
 * and one of them can be found and deleted without looking at the others.
 */
final class Entry {
    static final int ADDRESS = 6;
    static final int CHILD = 4;

    /** Before and after every address a row can have, to search for all rows with one key. */
    static final RowAddress FIRST = new RowAddress(0, 0);

    static final RowAddress LAST = new RowAddress(-1, -1); // All bits set, so the highest.

    private Entry() {}

    static byte[] of(byte[] key, RowAddress row) {
        return ByteBuffer.allocate(key.length + ADDRESS)
                .put(key)
                .putInt(row.page())
                .putShort((short) row.slot())
                .array();
    }

    static byte[] withChild(byte[] entry, int child) {
        return ByteBuffer.allocate(entry.length + CHILD).put(entry).putInt(child).array();
    }

    static byte[] withoutChild(byte[] entry) {
        return Arrays.copyOf(entry, entry.length - CHILD);
    }

    static int child(byte[] entry) {
        return ByteBuffer.wrap(entry).getInt(entry.length - CHILD);
    }

    static byte[] key(byte[] entry) {
        return Arrays.copyOf(entry, entry.length - ADDRESS);
    }

    static RowAddress row(byte[] entry) {
        ByteBuffer in = ByteBuffer.wrap(entry);
        int at = entry.length - ADDRESS;
        return new RowAddress(in.getInt(at), in.getShort(at + 4));
    }

    /**
     * What to store above two neighbouring leaves: higher than the last entry on the left and not
     * higher than the first on the right. If their keys differ, the row's address is left out, so
     * that a search for the key on the right does not have to look into the left leaf first.
     */
    static byte[] between(byte[] left, byte[] right) {
        byte[] key = key(right);
        return Arrays.equals(key(left), key) ? right : of(key, FIRST);
    }

    /** Compares two entries without child numbers: by key, then by address. */
    static int compare(byte[] a, byte[] b) {
        return compare(ByteBuffer.wrap(a), a.length, b);
    }

    /** The same, where the first entry is still in its page and its first bytes are the entry. */
    static int compare(ByteBuffer a, int length, byte[] b) {
        int keyA = length - ADDRESS;
        int keyB = b.length - ADDRESS;
        for (int i = 0; i < keyA && i < keyB; i++) {
            int order = (a.get(i) & 0xff) - (b[i] & 0xff);
            if (order != 0) return order;
        }
        if (keyA != keyB) return keyA - keyB; // The shorter text is the start of the longer one.
        for (int i = keyA; i < length; i++) {
            int order = (a.get(i) & 0xff) - (b[i] & 0xff);
            if (order != 0) return order;
        }
        return 0;
    }
}
