package rowcast.query;

import java.util.List;
import rowcast.row.Value;

/**
 * Looks up the partners of each row on the left in an index of the right table. Reads nothing that
 * does not fit and needs no memory, but every look walks down the tree and then to the rows. For
 * many rows that is far more work than reading the table once.
 */
final class IndexJoin extends Join {
    private final int leftColumn;
    private final IndexScan right;

    IndexJoin(Parts parts, List<Condition> rest, int leftColumn, IndexScan right, Plan plan) {
        super(label("an index", parts), parts, rest, right, plan);
        this.leftColumn = leftColumn;
        this.right = right;
    }

    @Override
    void search(List<Value> leftRow) {
        right.search(leftRow.get(leftColumn));
    }

    @Override
    List<Value> candidate() {
        return right.next();
    }
}
