package rowcast.index;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import rowcast.row.RowAddress;
import rowcast.row.Value;
import rowcast.storage.Page;
import rowcast.storage.PageSpace;
import rowcast.storage.PageType;
import rowcast.storage.PinnedPage;
import rowcast.trace.Trace;
import rowcast.trace.TraceEvent;

/**
 * An index: finds the rows with a certain key without reading the whole table, and returns rows in
 * key order. Every leaf is equally far from the root, holds sorted keys with the addresses of their
 * rows, and points to the leaf on its right. Several rows may have the same key.
 *
 * <p>The tree is known by its root page, and that number never changes. When the root is full, its
 * contents move down into two new pages.
 *
 * <p>Holds at most one page at a time, so it works with any pool. Two things follow. Use one object
 * per tree, because open cursors learn about changes from it. And a split writes several pages one
 * after another, so until there is a log, a crash or a failing disk in the middle can break the
 * tree.
 */
public final class BPlusTree {
    /** One node on the way down, and which of its children the search took. */
    private record Step(int page, int child) {}

    /**
     * The nodes from the root to a leaf. Every entry in the leaves further right is at least as
     * high as the limit. The last leaf has no limit: null.
     */
    record Way(List<Step> steps, byte[] limit) {
        int leaf() {
            return steps.getLast().page();
        }
    }

    private final PageSpace space;
    private final int root;
    private final NodeSize size;
    private final Trace trace;
    private long changes;

    /** Opens the tree with this root page. */
    public BPlusTree(PageSpace space, int root, Trace trace) {
        this(space, root, NodeSize.BY_BYTES, trace);
    }

    /**
     * Opens a tree that was made with a limit of keys per node. The limit is not stored, so it must
     * be the same every time.
     */
    public BPlusTree(PageSpace space, int root, int maxKeysPerNode, Trace trace) {
        this.space = space;
        this.root = root;
        this.size = new NodeSize(maxKeysPerNode);
        this.trace = trace;
        pin(root).close(); // Fails now, not at the first search, if this is not a tree.
    }

    public static BPlusTree create(PageSpace space, Trace trace) {
        return create(space, NodeSize.BY_BYTES, trace);
    }

    /** Makes a tree with 3 to 6 keys per node, small enough to draw. */
    public static BPlusTree create(PageSpace space, int maxKeysPerNode, Trace trace) {
        new NodeSize(maxKeysPerNode); // Checked before a page is taken.
        return new BPlusTree(space, space.take(PageType.TREE, 0), maxKeysPerNode, trace);
    }

    /** The most bytes that a key can take. */
    public static final int MAX_KEY = KeyFormat.MAX_LENGTH;

    /** Whether this value is short enough to be a key. If not, no tree contains it. */
    public static boolean canHold(Value key) {
        try {
            KeyFormat.encode(key);
            return true;
        } catch (KeyTooLongException e) {
            return false;
        }
    }

    public int root() {
        return root;
    }

    /** The rows with exactly this key, in order of their address. Reads one page per level. */
    public List<RowAddress> find(Value key) {
        var rows = new ArrayList<RowAddress>();
        var cursor = scan(KeyRange.exactly(key));
        while (cursor.next()) rows.add(cursor.row());
        return rows;
    }

    public Cursor scan(KeyRange range) {
        return new Cursor(this, range);
    }

    /** Adds a row under this key. Returns false if exactly this pair is already there. */
    public boolean insert(Value key, RowAddress row) {
        byte[] entry = entryFor(key, row);
        List<Step> path = wayTo(entry).steps();
        int at;
        try (var leaf = pin(path.getLast().page())) {
            at = firstAbove(leaf.page(), entry);
            if (at > 0 && compare(leaf.page(), at - 1, entry) == 0) return false;
        }
        changes++;
        put(path, path.size() - 1, at, entry);
        return true;
    }

    /** Takes out one row under this key. Returns false if this pair is not there. */
    public boolean delete(Value key, RowAddress row) {
        byte[] entry = entryFor(key, row);
        List<Step> path = wayTo(entry).steps();
        try (var leaf = pin(path.getLast().page())) {
            Page page = leaf.page();
            int at = firstAbove(page, entry) - 1;
            if (at < 0 || compare(page, at, entry) != 0) return false;
            changes++;
            page.removeAt(at);
            leaf.markDirty();
            if (trace.on()) {
                trace.emit(new TraceEvent.TreeDelete(root, page.number(), at, label(entry)));
            }
        }
        refill(path, path.size() - 1);
        return true;
    }

    private static byte[] entryFor(Value key, RowAddress row) {
        if (row.page() < 1 || row.slot() < 0 || row.slot() > Short.MAX_VALUE) {
            throw new IllegalArgumentException("not the address of a row: " + row);
        }
        return Entry.of(KeyFormat.encode(key), row);
    }

    // Searching

    /** The way to the leaf where this entry is, or would be. */
    Way wayTo(byte[] entry) {
        var steps = new ArrayList<Step>();
        byte[] limit = null;
        int id = root;
        while (true) {
            try (var pinned = pin(id)) {
                Page node = pinned.page();
                visited(node);
                if (node.level() == 0) {
                    steps.add(new Step(id, 0));
                    return new Way(steps, limit);
                }
                int child = firstAbove(node, entry);
                steps.add(new Step(id, child));
                if (child < node.slotCount()) {
                    limit = Entry.withoutChild(Node.entry(node, child));
                }
                id = child == 0 ? node.link() : Entry.child(Node.entry(node, child - 1));
            }
        }
    }

    /** The first slot whose entry is higher than this one. The slots are sorted, so halve them. */
    static int firstAbove(Page node, byte[] entry) {
        int low = 0;
        int high = node.slotCount();
        while (low < high) {
            int middle = (low + high) >>> 1;
            if (compare(node, middle, entry) > 0) high = middle;
            else low = middle + 1;
        }
        return low;
    }

    private static int compare(Page node, int slot, byte[] entry) {
        var stored = node.row(slot);
        int length = stored.remaining() - (node.level() == 0 ? 0 : Entry.CHILD);
        return Entry.compare(stored, length, entry);
    }

    // Growing

    /** Puts an entry into the node at this depth of the path, and splits the node if it is full. */
    private void put(List<Step> path, int depth, int at, byte[] entry) {
        Node full;
        boolean highest;
        try (var pinned = pin(path.get(depth).page())) {
            Page page = pinned.page();
            if (size.hasRoom(page, entry)) {
                page.insertAt(at, entry);
                pinned.markDirty();
                if (trace.on()) {
                    trace.emit(
                            page.level() == 0
                                    ? new TraceEvent.TreeInsert(
                                            root, page.number(), at, label(entry))
                                    : describe(Node.copyOf(page)));
                }
                return;
            }
            full = Node.copyOf(page);
            highest = isLastLeaf(page) && at == page.slotCount();
        }
        full.entries.add(at, entry);
        // Keys that only grow never come back to this leaf. So it stays full, and the new key
        // starts the next leaf alone.
        split(path, depth, full, highest ? at : size.cut(full.level, full.entries));
    }

    private void split(List<Step> path, int depth, Node full, int cut) {
        boolean isRoot = depth == 0;
        var left = new Node(isRoot ? takePage() : full.page, full.level);
        var right = new Node(takePage(), full.level);
        left.link = full.link;
        right.next = full.next;
        byte[] separator = share(full.entries, cut, left, right);
        if (trace.on()) {
            trace.emit(
                    new TraceEvent.TreeSplit(
                            root, full.page, left.page, right.page, label(separator)));
        }
        write(right);
        write(left);
        byte[] pointer = Entry.withChild(separator, right.page);
        if (isRoot) {
            var top = new Node(root, full.level + 1);
            top.link = left.page;
            top.entries.add(pointer);
            write(top);
        } else {
            put(path, depth - 1, path.get(depth - 1).child(), pointer);
        }
    }

    /** Cuts entries into two neighbours and returns the key that separates them. */
    private static byte[] share(List<byte[]> entries, int cut, Node left, Node right) {
        if (left.level == 0) {
            left.entries = entries.subList(0, cut);
            right.entries = entries.subList(cut, entries.size());
            left.next = right.page;
            return Entry.between(left.entries.getLast(), right.entries.getFirst());
        }
        byte[] middle = entries.get(cut);
        left.entries = entries.subList(0, cut);
        right.entries = entries.subList(cut + 1, entries.size());
        right.link = Entry.child(middle); // The key moves up, its child stays.
        return Entry.withoutChild(middle);
    }

    // Shrinking

    /** If the node at this depth has become too empty, merges it with a neighbour or borrows. */
    private void refill(List<Step> path, int depth) {
        try (var pinned = pin(path.get(depth).page())) {
            Page page = pinned.page();
            if (depth == 0 && page.level() == 0) return; // The only leaf may even be empty.
            boolean empty = page.slotCount() == 0;
            boolean needsHelp = depth == 0 || isLastLeaf(page) ? empty : size.tooEmpty(page);
            if (!needsHelp) return;
        }
        if (depth == 0) {
            shrink();
            return;
        }
        int child = path.get(depth - 1).child();
        int between = child == 0 ? 0 : child - 1; // The neighbour on the left, if there is one.
        Node parent = read(path.get(depth - 1).page());
        Node left = read(parent.child(between));
        Node right = read(parent.child(between + 1));

        var together = new ArrayList<>(left.entries);
        if (left.level > 0) {
            // The key between them comes down, so that the right one's first child has a key.
            together.add(Entry.withChild(parent.separator(between), right.link));
        }
        together.addAll(right.entries);

        if (size.fitInOneNode(together)) {
            merge(left, right, together);
            removeSeparator(parent.page, between);
        } else {
            byte[] separator = borrow(left, right, together);
            removeSeparator(parent.page, between);
            // The new key can be longer than the old one, so the parent may even have to split.
            put(path, depth - 1, between, Entry.withChild(separator, right.page));
        }
        refill(path, depth - 1);
    }

    private void merge(Node left, Node right, List<byte[]> together) {
        if (trace.on()) trace.emit(new TraceEvent.TreeMerge(root, left.page, right.page));
        left.entries = together;
        left.next = right.next;
        write(left);
        space.free(right.page);
    }

    private byte[] borrow(Node left, Node right, List<byte[]> together) {
        int before = left.entries.size();
        byte[] separator = share(together, size.cut(left.level, together), left, right);
        if (trace.on()) {
            int moved = left.entries.size() - before;
            int from = moved > 0 ? right.page : left.page;
            int to = moved > 0 ? left.page : right.page;
            trace.emit(
                    new TraceEvent.TreeBorrow(root, from, to, Math.abs(moved), label(separator)));
        }
        write(left);
        write(right);
        return separator;
    }

    private void removeSeparator(int parent, int number) {
        try (var pinned = pin(parent)) {
            pinned.page().removeAt(number);
            pinned.markDirty();
            if (trace.on()) trace.emit(describe(Node.copyOf(pinned.page())));
        }
    }

    /** The root has one child and no keys left: the child's contents move up into the root. */
    private void shrink() {
        Node child = read(read(root).link);
        var top = new Node(root, child.level);
        top.link = child.link;
        top.entries = child.entries;
        if (trace.on()) trace.emit(new TraceEvent.TreeShrink(root, child.page, child.level));
        write(top);
        space.free(child.page);
    }

    // Pages

    /**
     * The last leaf may be nearly empty, because a new highest key starts it alone. No other leaf
     * may: the last one only gets a leaf to its right when it is full.
     */
    private static boolean isLastLeaf(Page page) {
        return page.level() == 0 && page.next() == 0;
    }

    PinnedPage pin(int page) {
        return space.pin(page, PageType.TREE, root);
    }

    private int takePage() {
        return space.take(PageType.TREE, root);
    }

    Node read(int page) {
        try (var pinned = pin(page)) {
            return Node.copyOf(pinned.page());
        }
    }

    private void write(Node node) {
        try (var pinned = pin(node.page)) {
            node.writeTo(pinned.page());
            pinned.markDirty();
        }
        if (trace.on()) trace.emit(describe(node));
    }

    /**
     * Every node, each before the ones below it, told as in a trace. For drawing a tree that was
     * there before anybody listened.
     */
    public List<TraceEvent.TreeNode> nodes() {
        var nodes = new ArrayList<TraceEvent.TreeNode>();
        var waiting = new ArrayDeque<Integer>(List.of(root));
        while (!waiting.isEmpty()) {
            TraceEvent.TreeNode node = describe(read(waiting.remove()));
            nodes.add(node);
            waiting.addAll(node.children());
        }
        return nodes;
    }

    NodeSize size() {
        return size;
    }

    /** Goes up with every change, so that a cursor can tell when its place may have moved. */
    long changes() {
        return changes;
    }

    // Tracing

    void visited(Page node) {
        if (trace.on()) trace.emit(new TraceEvent.TreeVisit(root, node.number(), node.level()));
    }

    private static String label(byte[] entry) {
        return KeyFormat.describe(Entry.key(entry));
    }

    private TraceEvent.TreeNode describe(Node node) {
        var keys = new ArrayList<String>();
        var children = new ArrayList<Integer>();
        if (node.level > 0) children.add(node.link);
        for (byte[] entry : node.entries) {
            keys.add(label(node.level == 0 ? entry : Entry.withoutChild(entry)));
            if (node.level > 0) children.add(Entry.child(entry));
        }
        return new TraceEvent.TreeNode(
                root, node.page, node.level, List.copyOf(keys), List.copyOf(children), node.next);
    }
}
