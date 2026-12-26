package rowcast.index;

import java.util.ArrayList;
import java.util.List;
import rowcast.storage.Page;

/**
 * A copy of one tree node, for the steps that rewrite whole nodes. Searches and simple inserts work
 * on the page itself.
 *
 * <p>Above the leaves, the first child is the page's link and every other child sits next to the
 * lowest key that may be found in it:
 *
 * <pre>
 * link | 30 child | 60 child
 *  |        |          |
 * below 30  30 to 59   60 and up
 * </pre>
 */
final class Node {
    final int page;
    final int level;
    int link;
    int next;
    List<byte[]> entries = new ArrayList<>();

    Node(int page, int level) {
        this.page = page;
        this.level = level;
    }

    static Node copyOf(Page page) {
        var node = new Node(page.number(), page.level());
        node.link = page.link();
        node.next = page.next();
        for (int slot = 0; slot < page.slotCount(); slot++) node.entries.add(entry(page, slot));
        return node;
    }

    void writeTo(Page page) {
        page.clear();
        page.setLevel(level);
        page.setLink(link);
        page.setNext(next);
        for (int slot = 0; slot < entries.size(); slot++) {
            if (!page.insertAt(slot, entries.get(slot))) {
                throw new IllegalStateException("node " + this.page + " does not fit in its page");
            }
        }
    }

    int child(int number) {
        return number == 0 ? link : Entry.child(entries.get(number - 1));
    }

    /** The key between two children, without the child stored next to it. */
    byte[] separator(int number) {
        return Entry.withoutChild(entries.get(number));
    }

    static byte[] entry(Page page, int slot) {
        var bytes = page.row(slot);
        byte[] entry = new byte[bytes.remaining()];
        bytes.get(entry);
        return entry;
    }
}
