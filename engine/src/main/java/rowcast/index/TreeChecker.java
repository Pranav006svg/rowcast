package rowcast.index;

import java.util.ArrayList;
import java.util.List;
import rowcast.storage.Page;

/**
 * Reads a whole tree and fails if it breaks a rule. A broken tree usually still answers most
 * searches, so wrong results alone would show the damage late or never.
 *
 * <p>The rules: keys are in order inside every node and stay between the keys above it; all leaves
 * are equally deep; every node is at least a third full, except the root and the last leaf, which
 * must only hold a key; the links run through all leaves from left to right; and no page is used
 * twice. Whether pages were lost is for {@link rowcast.storage.PageSpace#checkEveryPageIsUsedOnce},
 * which needs the pages listed here.
 */
public final class TreeChecker {
    /** What the tree looks like. Fill is the part of the pages that is not free space. */
    public record Report(
            int height, long entries, List<Integer> pages, int leaves, double leafFill) {}

    private final BPlusTree tree;
    private final List<Integer> pages = new ArrayList<>();
    private final List<Node> leaves = new ArrayList<>(); // Without their entries, to save memory.
    private long entries;
    private long leafBytes;

    private TreeChecker(BPlusTree tree) {
        this.tree = tree;
    }

    public static Report check(BPlusTree tree) {
        var checker = new TreeChecker(tree);
        int height = tree.read(tree.root()).level + 1;
        checker.node(tree.root(), height - 1, null, null);
        checker.links();
        double fill = (double) checker.leafBytes / checker.leaves.size() / Page.CAPACITY;
        return new Report(
                height, checker.entries, List.copyOf(checker.pages), checker.leaves.size(), fill);
    }

    /** Entries must be at least low and below high. Null means there is no bound. */
    private void node(int id, int level, byte[] low, byte[] high) {
        Node node;
        int used;
        try (var pinned = tree.pin(id)) {
            Page page = pinned.page();
            node = Node.copyOf(page);
            used = Page.CAPACITY - page.freeSpace();
            require(node.level == level, id, "is on level " + node.level + ", not " + level);
            boolean isRoot = id == tree.root();
            // Found by its place in the tree, not by its link, which could be wrong.
            boolean isLastLeaf = level == 0 && high == null;
            boolean tooEmpty = isLastLeaf ? page.slotCount() == 0 : tree.size().tooEmpty(page);
            require(isRoot || !tooEmpty, id, "is too empty: " + used + " bytes");
        }
        // Levels go down by one each time, so a circle of pages cannot keep this going forever.
        pages.add(id);
        require(tree.size().fitInOneNode(node.entries), id, "has too many keys");

        byte[] before = low;
        for (int i = 0; i < node.entries.size(); i++) {
            byte[] entry = level == 0 ? node.entries.get(i) : node.separator(i);
            if (before != null) {
                int order = Entry.compare(before, entry);
                // The lowest entry of a child may be equal to the key above it.
                require(order < 0 || (order == 0 && i == 0), id, "has key " + i + " out of order");
            }
            before = entry;
        }
        if (high != null && before != null) {
            require(Entry.compare(before, high) < 0, id, "has a key that belongs further right");
        }

        if (level == 0) {
            require(node.link == 0, id, "is a leaf with a child");
            entries += node.entries.size();
            leafBytes += used;
            node.entries = List.of();
            leaves.add(node);
            return;
        }
        require(node.next == 0, id, "is above the leaves and has a next page");
        require(!node.entries.isEmpty(), id, "has only one child");
        for (int i = 0; i <= node.entries.size(); i++) {
            node(
                    node.child(i),
                    level - 1,
                    i == 0 ? low : node.separator(i - 1),
                    i == node.entries.size() ? high : node.separator(i));
        }
    }

    private void links() {
        for (int i = 0; i < leaves.size(); i++) {
            int right = i + 1 < leaves.size() ? leaves.get(i + 1).page : 0;
            Node leaf = leaves.get(i);
            require(
                    leaf.next == right,
                    leaf.page,
                    "links to page " + leaf.next + ", but the next leaf is " + right);
        }
        require(
                pages.stream().distinct().count() == pages.size(),
                tree.root(),
                "uses a page twice");
    }

    private void require(boolean holds, int page, String problem) {
        if (holds) return;
        throw new IllegalStateException("tree " + tree.root() + ": page " + page + " " + problem);
    }
}
