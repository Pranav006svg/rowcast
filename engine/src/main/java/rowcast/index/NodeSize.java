package rowcast.index;

import java.util.List;
import rowcast.storage.Page;

/**
 * Decides when a node is too full or too empty, and where to cut it. Normally this is about bytes.
 * For drawings and tests, a tree can be limited to a few keys per node instead, and then every key
 * counts as one.
 *
 * <p>The numbers fit together. The longest key takes less than a sixth of a page, and a node may
 * not be less than a third full. So a cut close to the middle always leaves two nodes that are full
 * enough. The last leaf may hold less; {@link BPlusTree} and {@link TreeChecker} know about that.
 */
final class NodeSize {
    static final int BY_BYTES = 0;

    private final int maxKeys;
    private final int capacity;

    NodeSize(int maxKeys) {
        // Six is how many of the longest keys fit into a page.
        if (maxKeys != BY_BYTES && (maxKeys < 3 || maxKeys > 6)) {
            throw new IllegalArgumentException("keys per node must be 3 to 6: " + maxKeys);
        }
        this.maxKeys = maxKeys;
        this.capacity = maxKeys == BY_BYTES ? Page.CAPACITY : maxKeys;
    }

    private int of(byte[] entry) {
        return maxKeys == BY_BYTES ? entry.length + Page.SLOT : 1;
    }

    private int of(List<byte[]> entries) {
        int total = 0;
        for (byte[] entry : entries) total += of(entry);
        return total;
    }

    /** The least that a node may hold. The root is allowed less. */
    private int least(int level) {
        if (maxKeys == BY_BYTES) return capacity / 3;
        // Cutting a leaf shares out all its keys. Above the leaves, one key moves up.
        return level == 0 ? (maxKeys + 1) / 2 : maxKeys / 2;
    }

    boolean hasRoom(Page node, byte[] entry) {
        return maxKeys == BY_BYTES ? of(entry) <= node.freeSpace() : node.slotCount() < maxKeys;
    }

    boolean tooEmpty(Page node) {
        int used = maxKeys == BY_BYTES ? capacity - node.freeSpace() : node.slotCount();
        return used < least(node.level());
    }

    boolean fitInOneNode(List<byte[]> entries) {
        return of(entries) <= capacity;
    }

    /** Where to cut entries that do not fit into one node, close to the middle. */
    int cut(int level, List<byte[]> entries) {
        return level == 0 ? cutLeaf(entries) : cutInner(entries);
    }

    /** How many entries of a leaf go to the left, so that both halves are as equal as they can. */
    private int cutLeaf(List<byte[]> entries) {
        int total = of(entries);
        int left = 0;
        int cut = 0;
        while (true) {
            int larger = Math.max(left, total - left);
            int next = left + of(entries.get(cut));
            if (Math.max(next, total - next) >= larger) return cut;
            left = next;
            cut++;
        }
    }

    /** Which entry of a node above the leaves moves up: the one that lies across the middle. */
    private int cutInner(List<byte[]> entries) {
        int total = of(entries);
        int left = 0;
        int cut = 0;
        while (2 * (left + of(entries.get(cut))) < total) left += of(entries.get(cut++));
        return cut;
    }
}
