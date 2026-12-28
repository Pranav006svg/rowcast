package rowcast.experiment.tree;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import rowcast.index.BPlusTree;
import rowcast.index.TreeChecker;
import rowcast.row.RowAddress;
import rowcast.row.Value;
import rowcast.storage.BufferPool;
import rowcast.storage.MemoryStorage;
import rowcast.storage.PageSpace;
import rowcast.trace.Trace;
import rowcast.trace.TraceEvent;

/**
 * Draws a tree of at most three keys per node after every step. The drawing uses only the events
 * the tree reports and never looks into the tree itself, which is how the website will do it.
 */
public final class TreeExample {
    private final Map<Integer, TraceEvent.TreeNode> nodes = new TreeMap<>();
    private final List<String> steps = new ArrayList<>();

    private TreeExample() {}

    public static void main(String[] args) {
        new TreeExample().run();
    }

    private void run() {
        var trace = Trace.to(this::follow);
        var pool = new BufferPool(new MemoryStorage(), 4, Trace.OFF);
        var tree = BPlusTree.create(new PageSpace(pool, trace), 3, trace);
        int root = tree.root();
        nodes.put(root, new TraceEvent.TreeNode(root, root, 0, List.of(), List.of(), 0));

        for (int key = 10; key <= 130; key += 10) insert(tree, key);
        System.out.println("LOOK UP 70 gives " + tree.find(new Value.Int(70)));
        show(null, root);
        insert(tree, 55); // Not the highest key, so this leaf is cut in the middle.
        for (int key : new int[] {130, 120, 110, 100}) {
            tree.delete(new Value.Int(key), new RowAddress(1, key));
            show("DELETE " + key, root);
        }
        TreeChecker.check(tree);
    }

    private void insert(BPlusTree tree, int key) {
        tree.insert(new Value.Int(key), new RowAddress(1, key));
        show("INSERT " + key, tree.root());
    }

    private void follow(TraceEvent event) {
        switch (event) {
            case TraceEvent.TreeNode node -> nodes.put(node.page(), node);
            case TraceEvent.PageFreed freed -> nodes.remove(freed.page());
            case TraceEvent.TreeInsert e -> {
                var keys = new ArrayList<>(nodes.get(e.page()).keys());
                keys.add(e.position(), e.key());
                leaf(e.page(), keys);
                steps.add("put " + e.key() + " into page " + e.page());
            }
            case TraceEvent.TreeDelete e -> {
                var keys = new ArrayList<>(nodes.get(e.page()).keys());
                keys.remove(e.position());
                leaf(e.page(), keys);
                steps.add("take " + e.key() + " out of page " + e.page());
            }
            case TraceEvent.TreeVisit e ->
                    steps.add("visit page " + e.page() + ", level " + e.level());
            case TraceEvent.TreeSplit e -> {
                // A leaf keeps the key, because the row's address is next to it.
                boolean leaf = nodes.get(e.page()).level() == 0;
                String up = leaf ? "is copied up" : "moves up";
                steps.add(
                        "SPLIT page %d into %d and %d, %s %s"
                                .formatted(e.page(), e.left(), e.right(), e.separator(), up));
            }
            case TraceEvent.TreeBorrow e ->
                    steps.add(
                            "BORROW %d key(s) from page %d for page %d, the key above becomes %s"
                                    .formatted(e.keys(), e.from(), e.to(), e.separator()));
            case TraceEvent.TreeMerge e ->
                    steps.add("MERGE page " + e.freed() + " into page " + e.kept());
            case TraceEvent.TreeShrink e ->
                    steps.add("SHRINK: page " + e.freed() + " moves up into the root");
            default -> {}
        }
    }

    private void leaf(int page, List<String> keys) {
        nodes.computeIfPresent(
                page,
                (id, old) ->
                        new TraceEvent.TreeNode(old.tree(), id, 0, keys, List.of(), old.next()));
    }

    private void show(String title, int root) {
        if (title != null) System.out.println(title);
        for (String step : steps) System.out.println("    " + step);
        steps.clear();
        if (title == null) {
            System.out.println();
            return;
        }
        System.out.println();
        List<StringBuilder> lines = new ArrayList<>();
        for (int i = 0; i <= nodes.get(root).level(); i++) lines.add(new StringBuilder());
        draw(root, 0, lines);
        for (StringBuilder line : lines)
            System.out.println("    " + line.toString().stripTrailing());
        System.out.println();
    }

    /** Draws a node above the middle of its children. Returns where its middle is. */
    private int draw(int page, int depth, List<StringBuilder> lines) {
        TraceEvent.TreeNode node = nodes.get(page);
        String box = "p" + page + "[" + String.join(" ", node.keys()) + "]";
        StringBuilder line = lines.get(depth);
        int start = line.length();
        if (node.level() > 0) {
            int first = -1;
            int last = 0;
            for (int child : node.children()) {
                last = draw(child, depth + 1, lines);
                if (first < 0) first = last;
            }
            start = Math.max(start, (first + last) / 2 - box.length() / 2);
        }
        line.append(" ".repeat(start - line.length())).append(box);
        int middle = start + box.length() / 2;
        line.append(node.level() > 0 ? "   " : node.next() == 0 ? "" : " -> ");
        return middle;
    }
}
