package rowcast.index;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import rowcast.row.RowAddress;
import rowcast.row.Value;

/**
 * Walks through a range of a tree in key order, one row at a time:
 *
 * <pre>while (cursor.next()) use(cursor.row());</pre>
 *
 * <p>It copies what it needs from one leaf and lets the page go, so a slow reader holds nothing.
 * The tree may change while a cursor is open. The cursor then searches again for the place just
 * after the last entry it returned, because that entry's leaf may have been split or merged.
 */
public final class Cursor {
    private final BPlusTree tree;
    private final byte[] end;
    private final List<byte[]> copied = new ArrayList<>();
    private byte[] position;
    private RowAddress row;
    private int at;
    private int nextLeaf;
    private long treeChanges = -1; // No tree has this count, so the first step is a search.

    Cursor(BPlusTree tree, KeyRange range) {
        this.tree = tree;
        this.position = range.start();
        this.end = range.end();
    }

    public boolean next() {
        if (treeChanges != tree.changes()) {
            treeChanges = tree.changes();
            BPlusTree.Way way = tree.wayTo(position);
            copyFrom(way.leaf(), false);
            boolean restIsTooHigh =
                    end != null && way.limit() != null && Entry.compare(way.limit(), end) > 0;
            if (restIsTooHigh) nextLeaf = 0;
        }
        while (at == copied.size()) {
            if (nextLeaf == 0) return false;
            copyFrom(nextLeaf, true);
        }
        position = copied.get(at++);
        row = Entry.row(position);
        return true;
    }

    /** The row that the last call of {@link #next} found. */
    public RowAddress row() {
        if (row == null) throw new IllegalStateException("call next first");
        return row;
    }

    /** Whether the row was found under exactly this key. For checking an index. */
    public boolean hasKey(Value key) {
        return Arrays.equals(Entry.key(position), KeyFormat.encode(key));
    }

    private void copyFrom(int leaf, boolean throughLink) {
        copied.clear();
        at = 0;
        try (var pinned = tree.pin(leaf)) {
            var page = pinned.page();
            if (throughLink) tree.visited(page); // Otherwise the search has reported it.
            nextLeaf = page.next();
            for (int slot = BPlusTree.firstAbove(page, position); slot < page.slotCount(); slot++) {
                byte[] entry = Node.entry(page, slot);
                if (end != null && Entry.compare(entry, end) > 0) {
                    nextLeaf = 0;
                    return;
                }
                copied.add(entry);
            }
        }
    }
}
