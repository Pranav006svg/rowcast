# What does the B+ tree save?

**One row out of a million: 4 page reads instead of 18,482. Many rows in no particular order: worse than reading the whole table, once more than about 2% of it is wanted.**

- Date: 26 December 2026
- Commit: `b35cfe4`
- Machine: laptop, Intel Core i9-14900HX, 32 GB RAM, Windows 11
- Java: Temurin 25.0.5.1

**Changed since:** an index filled in order now has full leaves. [The new numbers](2026-12-28-end-split.md) replace the "in order" ones here.

These are page counts, not times. They come out the same on every run. The table has an `id` that grows with each row and a `number` in random order, with an index on each: one index got its keys in order, the other at random. Keys are 8-byte integers. A page holds 4,060 bytes of entries.

## One row by its key

| Rows | Height | Reads: index + row | With a pool of 100 pages | Full scan |
|---|---|---|---|---|
| 1,000 | 2 | 2 + 1 | 0 | 18 |
| 100,000 | 3 | 3 + 1 | 0.89 + 0.98 | 1,815 |
| 1,000,000 | 3 | 3 + 1 | 1.04 + 1.00 | 18,482 |

The third column uses a pool of one page, so nothing is remembered between nodes. With 100 pages, the root and most of the level below it stay in memory. The pool column is the average of 100,000 random lookups on the index filled at random. The index filled in order has more pages and needs 0.94 and 1.36 index reads.

## Keys in order or at random

| 1,000,000 keys | In order | At random |
|---|---|---|
| Leaves are full to | 50.1% | 68.2% |
| Pages | 9,451 | 6,928 |
| Page reads while inserting, pool of 100 | 0 | 936,139 |
| Page writes while inserting, pool of 100 | 18,904 | 944,913 |

**In order wastes half of every leaf.** A full leaf is cut in the middle. When keys only grow, nothing ever goes into the left half again. This is the usual case for an auto-increment id. Other databases cut at the end when the new key is the highest; Rowcast does not yet.

**At random is slow to build** when the index does not fit in memory: nearly every key needs another leaf, so nearly every insert reads one page and writes one.

## Where a full scan wins

Fetching a range of keys from 1,000,000 rows, pool of 100 pages. A full scan is 18,482 reads.

| Rows wanted | Rows lie in key order | Rows lie in no order |
|---|---|---|
| 100 | 3 | 102 |
| 1,000 (0.1%) | 28 | 1,008 |
| 10,000 (1%) | 273 | 10,005 |
| 100,000 (10%) | 2,750 | 100,205, 5.4 times a scan |
| 1,000,000 (all) | 27,827, 1.5 times a scan | 1,001,534, 54 times a scan |

In no order, each row costs about one read. A table page holds 54 rows, so the index stops paying at about one row in 54. This is why a planner needs to guess the number of rows before it chooses an index.

In a table of 1,000 rows, even 100 rows cost 17 reads against 18 for the scan.

These counts leave out the root and the table's first page, which were already in memory.

## Long keys

| 100,000 text keys, at random | Height | Pages | Keys per leaf |
|---|---|---|---|
| 10 bytes | 3 | 769 | 131.6 |
| 100 bytes | 4 | 4,124 | 25.2 |
| 640 bytes, close to the limit | 7 | 28,761 | 4.3 |

## Deleting at random

| Deleted from 1,000,000 | Pages in the tree | Leaves full to | Free pages |
|---|---|---|---|
| 0% | 6,928 | 68.2% | 0 |
| 50% | 4,741 | 50.0% | 2,187 |
| 90% | 919 | 51.5% | 6,009 |
| 99% | 94 | 50.3% | 6,834 |

Free pages are used again, but the file never gets smaller.

## Do the tests notice a broken tree?

18 mistakes were put into copies of the engine, one at a time: 5 in splits, 3 in leaf links, 6 in merges, 1 in borrowing, 1 in the root and 2 in scans. The tests caught 18 of 18. One of them, a cursor that does not notice changes to the tree, was caught by a single test.

## Commands

```
./gradlew :experiments:tree:measureTree
./gradlew :experiments:tree:breakTree
```

## Raw output

```
== 1,000 rows
  table: 18 pages, read by every full scan
  index filled in order:  height 2, 10 pages, leaves 52.0% full, 111.1 keys per leaf
  index filled at random: height 2, 9 pages, leaves 58.5% full, 125.0 keys per leaf
  100,000 lookups, index filled in order, pool of 1: 2.00 reads in the index, 1.00 for the row
  100,000 lookups, index filled at random, pool of 1: 2.00 reads in the index, 1.00 for the row
  100,000 lookups, index filled in order, pool of 100: 0.00 reads in the index, 0.00 for the row
  100,000 lookups, index filled at random, pool of 100: 0.00 reads in the index, 0.00 for the row
  range of 10 rows, in the table's order: 1 reads, 0.06 times a full scan
  range of 10 rows, in no order: 8 reads, 0.44 times a full scan
  range of 100 rows, in the table's order: 2 reads, 0.11 times a full scan
  range of 100 rows, in no order: 17 reads, 0.94 times a full scan
  range of 1,000 rows, in the table's order: 26 reads, 1.44 times a full scan
  range of 1,000 rows, in no order: 25 reads, 1.39 times a full scan

== 100,000 rows
  table: 1,815 pages, read by every full scan
  index filled in order:  height 3, 945 pages, leaves 50.1% full, 107.1 keys per leaf
  index filled at random: height 3, 670 pages, leaves 70.4% full, 150.4 keys per leaf
  100,000 lookups, index filled in order, pool of 1: 3.00 reads in the index, 1.00 for the row
  100,000 lookups, index filled at random, pool of 1: 3.00 reads in the index, 1.00 for the row
  100,000 lookups, index filled in order, pool of 100: 0.94 reads in the index, 0.98 for the row
  100,000 lookups, index filled at random, pool of 100: 0.89 reads in the index, 0.98 for the row
  range of 10 rows, in the table's order: 2 reads, 0.00 times a full scan
  range of 10 rows, in no order: 12 reads, 0.01 times a full scan
  range of 100 rows, in the table's order: 3 reads, 0.00 times a full scan
  range of 100 rows, in no order: 100 reads, 0.06 times a full scan
  range of 1,000 rows, in the table's order: 28 reads, 0.02 times a full scan
  range of 1,000 rows, in no order: 963 reads, 0.53 times a full scan
  range of 10,000 rows, in the table's order: 273 reads, 0.15 times a full scan
  range of 10,000 rows, in no order: 9,529 reads, 5.25 times a full scan
  range of 100,000 rows, in the table's order: 2,749 reads, 1.51 times a full scan
  range of 100,000 rows, in no order: 95,337 reads, 52.53 times a full scan

== 1,000,000 rows
  table: 18,482 pages, read by every full scan
  index filled in order:  height 3, 9,451 pages, leaves 50.1% full, 107.0 keys per leaf
  index filled at random: height 3, 6,928 pages, leaves 68.2% full, 145.7 keys per leaf
  100,000 lookups, index filled in order, pool of 1: 3.00 reads in the index, 1.00 for the row
  100,000 lookups, index filled at random, pool of 1: 3.00 reads in the index, 1.00 for the row
  100,000 lookups, index filled in order, pool of 100: 1.36 reads in the index, 1.00 for the row
  100,000 lookups, index filled at random, pool of 100: 1.04 reads in the index, 1.00 for the row
  range of 100 rows, in the table's order: 3 reads, 0.00 times a full scan
  range of 100 rows, in no order: 102 reads, 0.01 times a full scan
  range of 1,000 rows, in the table's order: 28 reads, 0.00 times a full scan
  range of 1,000 rows, in no order: 1,008 reads, 0.05 times a full scan
  range of 10,000 rows, in the table's order: 273 reads, 0.01 times a full scan
  range of 10,000 rows, in no order: 10,005 reads, 0.54 times a full scan
  range of 100,000 rows, in the table's order: 2,750 reads, 0.15 times a full scan
  range of 100,000 rows, in no order: 100,205 reads, 5.42 times a full scan
  range of 1,000,000 rows, in the table's order: 27,827 reads, 1.51 times a full scan
  range of 1,000,000 rows, in no order: 1,001,534 reads, 54.19 times a full scan

inserting 100,000 keys in order, pool of 100: 0 reads, 1,892 writes
inserting 100,000 keys at random, pool of 100: 56,969 reads, 58,184 writes
inserting 1,000,000 keys in order, pool of 100: 0 reads, 18,904 writes
inserting 1,000,000 keys at random, pool of 100: 936,139 reads, 944,913 writes
100,000 text keys of 10 bytes, at random: height 3, 769 pages, leaves 68.1% full, 131.6 keys per leaf
100,000 text keys of 100 bytes, at random: height 4, 4,124 pages, leaves 68.8% full, 25.2 keys per leaf
100,000 text keys of 640 bytes, at random: height 7, 28,761 pages, leaves 69.3% full, 4.3 keys per leaf

== Deleting at random
  1,000,000 keys: height 3, 6,928 pages, leaves 68.2% full, 145.7 keys per leaf
  50% deleted: height 3, 4,741 pages, leaves 50.0% full, 106.9 keys per leaf, file 6,929 pages, 2,187 of them free
  90% deleted: height 3, 919 pages, leaves 51.5% full, 110.1 keys per leaf, file 6,929 pages, 6,009 of them free
  99% deleted: height 2, 94 pages, leaves 50.3% full, 107.5 keys per leaf, file 6,929 pages, 6,834 of them free
```
