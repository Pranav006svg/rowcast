package rowcast.catalog;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import rowcast.disk.FileStorage;
import rowcast.row.RowAddress;
import rowcast.row.RowStore;
import rowcast.row.Value;
import rowcast.sql.SyntaxNode.ColumnType;
import rowcast.storage.BufferPool;
import rowcast.storage.MemoryStorage;
import rowcast.storage.PageSpace;
import rowcast.trace.Trace;

class CatalogTest {
    private static final List<Column> COLUMNS =
            List.of(
                    new Column("Name", ColumnType.TEXT, true, false),
                    new Column("id", ColumnType.INTEGER, false, true),
                    new Column("பிறந்த நாள்", ColumnType.DATE, false, false));

    @TempDir Path folder;

    @Test
    void everythingIsThereAgainAfterClosing() {
        Path file = folder.resolve("catalog.db");
        RowAddress row;
        try (var pool = new BufferPool(new FileStorage(file), 4, Trace.OFF)) {
            var catalog = new Catalog(new PageSpace(pool, Trace.OFF), Trace.OFF);
            var students = catalog.createTable("Students", COLUMNS);
            catalog.createTable("empty", COLUMNS.subList(0, 1));
            var byName = catalog.createIndex(students, "by_name", 0);
            row = students.rows().insert(1, List.of(new Value.Text("Asha")));
            byName.tree().insert(new Value.Text("Asha"), row);
        }
        try (var pool = new BufferPool(new FileStorage(file), 4, Trace.OFF)) {
            var catalog = new Catalog(new PageSpace(pool, Trace.OFF), Trace.OFF);
            assertEquals(
                    List.of("empty", "Students"),
                    catalog.tables().stream().map(Table::name).toList());
            var students = catalog.table("STUDENTS");
            assertEquals(COLUMNS, students.columns());
            assertEquals(row, students.indexes().get(1).tree().find(new Value.Text("Asha")).get(0));
            assertEquals(new Value.Text("Asha"), students.rows().read(row).values().getFirst());

            var primary = students.indexes().get(0);
            assertTrue(primary.primaryKey());
            assertEquals(1, primary.column());
            assertEquals(List.of(), catalog.table("empty").indexes());
        }
    }

    @Test
    void namesIgnoreCapitalsAndKeepTheirSpelling() {
        var pool = new BufferPool(new MemoryStorage(), 4, Trace.OFF);
        var catalog = new Catalog(new PageSpace(pool, Trace.OFF), Trace.OFF);
        var table = catalog.createTable("Students", COLUMNS);
        assertEquals(table, catalog.table("sTUDENTS"));
        assertEquals("Students", catalog.table("students").name());
        assertNull(catalog.table("student"));
        assertEquals(0, table.column("NAME"));
        assertEquals(1, table.column("ID"));
        assertEquals(2, table.column("பிறந்த நாள்"));
        assertEquals(-1, table.column("names"));

        catalog.createIndex(table, "By_Name", 0);
        assertTrue(catalog.hasIndex("by_name"));
        assertFalse(catalog.hasIndex("primary key"));
    }

    /** More tables than one page can describe, in a pool that cannot hold them. */
    @Test
    void manyTablesFillManyPages() {
        var storage = new MemoryStorage();
        var pool = new BufferPool(storage, 3, Trace.OFF);
        var space = new PageSpace(pool, Trace.OFF);
        var catalog = new Catalog(space, Trace.OFF);
        for (int i = 0; i < 100; i++) catalog.createTable("t" + i, COLUMNS);
        pool.flush();

        var again = new Catalog(space, Trace.OFF);
        assertEquals(100, again.tables().size());
        for (int i = 0; i < 100; i++) assertEquals(COLUMNS, again.table("T" + i).columns());
        space.checkEveryPageIsUsedOnce(again.pages());
        assertTrue(new RowStore(space, space.catalogPage(), Trace.OFF).pages().size() > 1);
    }

    @Test
    void aCursorHoldsNoPageAndSeesEveryRowOnce() {
        var pool = new BufferPool(new MemoryStorage(), 1, Trace.OFF);
        var rows = RowStore.create(new PageSpace(pool, Trace.OFF), Trace.OFF);
        var cursor = rows.scan();
        assertFalse(cursor.next());
        assertFalse(cursor.next(), "asking again after the end is harmless");

        var expected = new ArrayList<RowAddress>();
        for (int i = 0; i < 500; i++) expected.add(rows.insert(1, List.of(new Value.Int(i))));
        var found = new ArrayList<RowAddress>();
        for (var all = rows.scan(); all.next(); ) {
            assertEquals(List.of(), pool.pinnedPages());
            assertEquals(new Value.Int(found.size()), all.row().values().getFirst());
            found.add(all.address());
        }
        assertEquals(expected, found);
    }
}
