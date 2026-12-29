package rowcast.catalog;

import rowcast.index.BPlusTree;

/**
 * An index on one column, given by its place in the table. A primary key has one too, which refuses
 * the same value twice; its name is only for people. The tree is opened once and shared, because
 * open cursors learn about changes from that one object.
 */
public record Index(String name, int column, boolean primaryKey, BPlusTree tree) {}
