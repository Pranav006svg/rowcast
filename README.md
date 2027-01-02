# Rowcast

[![CI](https://github.com/Pranav006svg/rowcast/actions/workflows/ci.yml/badge.svg)](https://github.com/Pranav006svg/rowcast/actions/workflows/ci.yml)

Rowcast is a SQL database being written from scratch in Java, with a small neural network that will help it choose faster query plans.

**In progress.** It runs SQL with joins and groups from a small command-line shell and keeps the data in a file. A web page plays six recorded queries step by step, but it is not online yet and you cannot type your own SQL there. Transactions, crash recovery and the neural network are not built yet.

## Why

I've used MySQL since 10th standard and have made more than 50 databases with it, but I never knew what happened after I pressed Enter. I'm building my own database to find out.

## Try it

You need JDK 25. On Windows, use `gradlew.bat` and `rowcast.bat`.

```
./gradlew -q :shell:installDist
shell/build/install/rowcast/bin/rowcast students.db
```

```
rowcast> CREATE TABLE students (id INT PRIMARY KEY, name TEXT NOT NULL, city TEXT);
rowcast> INSERT INTO students VALUES (1, 'Asha', 'Chennai'), (2, 'Bala', NULL);
rowcast> CREATE TABLE marks (student INT, mark INT);
rowcast> INSERT INTO marks VALUES (1, 91), (1, 78);
rowcast> SELECT name, COUNT(mark), AVG(mark) FROM students LEFT JOIN marks ON id = student GROUP BY name;
```

`.steps on` shows every step of a query asking the one below for its next row, and `.indexes off` shows what an index saves. `.join loop`, `.join hash` and `.join index` choose how tables are joined. `.help` lists the rest.

To watch recorded queries run, you need Node 24 and pnpm 12. Then open http://localhost:3000:

```
cd site
pnpm install
pnpm dev
```

To run the tests: `./gradlew build`. With Node 24, `./gradlew :experiments:browser:browserCheck` compiles the engine to WebAssembly and fails if any answer differs from the JVM.

## What is here

- [`Database`](engine/src/main/java/rowcast/query/Database.java) is the front door: SQL in, rows out. [`Binder`](engine/src/main/java/rowcast/query/Binder.java) checks names and types before anything runs, [`Planner`](engine/src/main/java/rowcast/query/Planner.java) stacks up the steps, and each [`Step`](engine/src/main/java/rowcast/query/Step.java) asks the one below for [one row at a time](docs/ARCHITECTURE.md#running-a-query).
- [`Joins`](engine/src/main/java/rowcast/query/Joins.java) picks one of [three ways to join](docs/ARCHITECTURE.md#joining-tables): [`NestedLoopJoin`](engine/src/main/java/rowcast/query/NestedLoopJoin.java), [`HashJoin`](engine/src/main/java/rowcast/query/HashJoin.java) or [`IndexJoin`](engine/src/main/java/rowcast/query/IndexJoin.java). [`Group`](engine/src/main/java/rowcast/query/Group.java) puts rows into [groups](docs/ARCHITECTURE.md#groups), and [`Tally`](engine/src/main/java/rowcast/query/Tally.java) works out `COUNT`, `SUM`, `AVG`, `MIN` and `MAX`.
- [`Formula`](engine/src/main/java/rowcast/query/Formula.java) works out expressions, with SQL's true, false and unknown. [`Change`](engine/src/main/java/rowcast/query/Change.java) collects what an `INSERT`, `UPDATE` or `DELETE` will do and checks it before the first row is written.
- [`Catalog`](engine/src/main/java/rowcast/catalog/Catalog.java) remembers the tables, columns and indexes, in a table of its own.
- [`Shell`](shell/src/main/java/rowcast/shell/Shell.java) is the command-line program.
- [`Parser`](engine/src/main/java/rowcast/sql/Parser.java) turns SQL text into a [tree](docs/ARCHITECTURE.md#reading-sql), with one method for each level of precedence and no library. It reads `CREATE TABLE`, `CREATE INDEX`, `INSERT`, `UPDATE`, `DELETE` and `SELECT` with `JOIN`, `WHERE`, `GROUP BY`, `HAVING`, `ORDER BY` and `LIMIT`. [`Tokenizer`](engine/src/main/java/rowcast/sql/Tokenizer.java) cuts the text into words, and [`SqlException`](engine/src/main/java/rowcast/sql/SqlException.java) draws the line and the `^`.
- [`Storage`](engine/src/main/java/rowcast/storage/Storage.java) is the only way the engine reads or writes pages. [`FileStorage`](engine/src/main/java/rowcast/disk/FileStorage.java) keeps them in a file and [`MemoryStorage`](engine/src/main/java/rowcast/storage/MemoryStorage.java) in memory, for the browser. Both pass the same tests. A file that is already open is refused, so two programs cannot overwrite each other.
- [`BufferPool`](engine/src/main/java/rowcast/storage/BufferPool.java) keeps pages in memory. A page in use cannot leave, and a changed page is written when it leaves, on flush or on close. [`EvictionOrder`](engine/src/main/java/rowcast/storage/EvictionOrder.java) picks the page to give up, so that a table scan does not push out the popular ones.
- [`Page`](engine/src/main/java/rowcast/storage/Page.java) lays out rows inside 4 KB. A row is found by page number and slot number, which stay the same when the row moves inside its page.
- [`BPlusTree`](engine/src/main/java/rowcast/index/BPlusTree.java) is an index: look up a key, or walk through a range in order. Several rows may have the same key. [`KeyFormat`](engine/src/main/java/rowcast/index/KeyFormat.java) turns values into bytes that sort correctly, and [`TreeChecker`](engine/src/main/java/rowcast/index/TreeChecker.java) reads a whole tree and fails if it breaks a rule.
- [`PageSpace`](engine/src/main/java/rowcast/storage/PageSpace.java) lets tables and indexes share one file. Every page names its type and its owner, and freed pages are used again.
- [`Pager`](engine/src/main/java/rowcast/storage/Pager.java) gives each page a checksum when it is written and checks it when it is read. A changed byte is reported as a damaged page, not returned as data.
- [`RowFormat`](engine/src/main/java/rowcast/row/RowFormat.java) turns integers, decimals, text, booleans, dates and nulls into bytes. Each row also stores which transaction created it and which deleted it. Transactions themselves do not exist yet.
- [`Trace`](engine/src/main/java/rowcast/trace/Trace.java) reports page reads and writes, what the buffer pool does with each page, row changes, each token and part of a statement, every row that one step of a query gives to the next, what a join looks up and which group a row goes into, and every tree node that is visited, split or merged, as they happen.
- [`site`](site) is the page that plays a recorded query: the rows moving along a map, the pages in memory, the way through an index and the SQL behind each step. [`state.ts`](site/lib/state.ts) works out every moment from the engine's events alone, and [`layout.ts`](site/lib/layout.ts) draws the map from the plan, so [no query has its own drawing](docs/ARCHITECTURE.md#how-the-player-works). [`RecordRuns`](experiments/sql/src/main/java/rowcast/experiment/sql/RecordRuns.java) makes the recordings, and CI fails if the engine would now record something else.
- [`experiments/browser`](experiments/browser) runs the engine code, and other database-shaped work, on the JVM and as WebAssembly, and compares the two. CI does this in Node; `browsers.mjs` does it in Chromium, Firefox and WebKit.
- [`experiments/pool`](experiments/pool) compares ways to run the buffer pool and counts what it saves.
- [`experiments/tree`](experiments/tree) counts what the index saves, breaks the tree on purpose to see if the tests notice, and draws a small tree step by step.
- [`experiments/sql`](experiments/sql) shows a statement step by step, asks SQLite about precedence, measures the three ways to join, and breaks the parser and the query engine on purpose.
- [The architecture](docs/ARCHITECTURE.md) describes the full design, most of which is not built yet.

## Results so far

**The answers.** 10,845 random queries gave the same rows as SQLite, each run with an index on every column and again without any. So did 3,225 random changes, 394 of which broke a rule and had to change nothing. The files were closed and reopened 707 times along the way. There are [27 known places where the rules differ](bench/results/2026-12-29-queries.md#where-the-rules-differ), mostly because Rowcast stops with an error where SQLite converts a value. 49 mistakes put into the engine on purpose were [all caught](bench/results/2026-12-29-queries.md#do-the-tests-notice-a-broken-query-engine). Speed has not been compared with SQLite yet.

**Joins and groups.** 8,000 random queries, 2,366 of them with three tables, gave the same rows as SQLite in all three ways to join. 6,924 of them found rows. All 47 mistakes put into joins and groups were [caught](bench/results/2026-12-30-joins.md#do-the-tests-notice-a-broken-join), and [13 more differences](bench/results/2026-12-30-joins.md#the-same-rows-as-sqlite) are listed.

**Which way to join.** None is always best. The fastest is in bold:

| Left x right | Nested loop | Hash join | Index join |
|---|---|---|---|
| 100 x 100 | 1.096 ms | **0.025 ms** | 0.040 ms |
| 10 x 1,000,000 | 1,655 ms | 322 ms | **0.025 ms** |
| 100,000 x 1,000,000 | not run | **499 ms** | 4,343 ms |

Rowcast takes the hash join whenever it can, so today it is wrong in the second row. The planner that will choose is not built yet. Storing a million rows for a hash join took 247.2 MB, and with 128 MB for Java it failed. [All sizes, page reads and commands](bench/results/2026-12-30-joins.md).

**The parser.** A mistake is shown where it is:

```
Line 1, column 13: expected an operator, AS, a comma or FROM, but found FORM. Did you mean FROM?
SELECT name FORM students
            ^
```

20,000 random statements, each written in two ways, gave the same tree back. For 20,000 random conditions without brackets, SQLite gave the same answer when Rowcast's grouping was added as brackets. [How it was tested](bench/results/2026-12-28-parser.md). 46 mistakes put into the parser on purpose were [all caught](bench/results/2026-12-30-joins.md#do-the-tests-notice-a-broken-join).

**The index.** Page reads to find one row by its key, with nothing in memory:

| Rows | Through the index | Full scan |
|---|---|---|
| 1,000 | 3 | 18 |
| 100,000 | 4 | 1,815 |
| 1,000,000 | 4 | 18,482 |

The index loses when many rows are wanted. Fetching 10% of a million rows in random order took 100,205 reads, 5.4 times a full scan. [All counts and commands](bench/results/2026-12-26-b-plus-tree.md).

**Keys in order.** An id that grows with every row used to leave every leaf half empty. Now the last leaf stays full and the new key starts the next one:

| 1,000,000 keys | Pages before | Pages now | Leaves full, before | Leaves full, now |
|---|---|---|---|---|
| In order | 9,451 | 4,748 | 50.1% | 99.7% |
| Each up to 10 places late | 9,451 | 9,136 | 50.1% | 51.8% |
| At random | 6,928 | 6,928 | 68.2% | 68.2% |

It hardly helps when keys are only almost in order. Full leaves also have no room: adding 1% more keys in between brought the 4,748 pages to 8,875. [Before, after and the costs](bench/results/2026-12-28-end-split.md).

**Is the tree correct?** A million random operations from a fixed seed gave the same answers as Java's sorted map, with 8 pages of memory and the file closed and reopened every 50,000 operations. 27 mistakes put into the tree and its checker on purpose were [all caught](bench/results/2026-12-28-end-split.md#do-the-tests-notice-a-broken-tree).

**The buffer pool.** Page reads and writes for the same work on a table of 791 pages:

| Work | No pool | Pool of 100 pages |
|---|---|---|
| Insert 50,000 rows | 49,999 reads, 51,582 writes | 0 reads, 2,373 writes |
| 100,000 lookups, 90% for 100 popular rows | 100,000 reads | 16,095 reads |
| 100,000 lookups, any row | 100,000 reads | 87,510 reads |
| 3 full scans | 2,373 reads | 2,184 reads |

It helps little when rows are wanted at random or the whole table is scanned, and a pool of 10 pages made random lookups slower than no pool. [All sizes, times and commands](bench/results/2026-12-24-buffer-pool.md).

**Which page leaves.** With a table scan running beside lookups and a pool a tenth of the table's size, 69.1% of lookups found their page in memory, against 43.0% with the usual least-recently-used rule. In a few other cases that rule was slightly better. [The comparison](bench/results/2026-12-24-eviction.md).

**In the browser.** These numbers come from an experiment shaped like the engine, not the engine itself. The WebAssembly build gave the same answers as the JVM in Chromium, Firefox and WebKit. In Chromium it was 1.4 to 5.1 times slower, depending on the work. Compiling to JavaScript instead gave wrong results for the neural network, so Rowcast will not use it. [Numbers, machine and commands](bench/results/2026-12-22-browser.md).

## Limits today

- The web page plays recordings only. A recording keeps at most 12,000 events; one of the six had more, and the page says where it was cut. It has been tested in Chromium, Firefox and WebKit at phone sizes, but not yet on a real phone.
- There is no `RIGHT JOIN`, `DISTINCT`, `LIKE`, `UNION` or query inside a query, and tables cannot be changed or dropped. Only the first mistake in a statement is reported.
- An index is used only for `column = value`. A range such as `age > 18` reads the whole table.
- Tables are joined in the order they are written, and `WHERE` is tested after all joins. With a join, no index is used for `WHERE`.
- Sorting, groups, the right table of a hash join, and all rows changed by one statement must fit in memory.
- There are no transactions. Each statement stands alone.
- A crash loses every change made since the last flush (the shell flushes after each statement), because changed pages wait in memory and there is no log yet.
- A crash can also break an index. A split changes several pages, and a crash can save some of them and not the others. The planned log will record a split as one change.
- A row must fit in one page: at most 4,056 bytes, including 18 bytes of its own bookkeeping. A larger one is refused with an error.
- An indexed value can take at most 650 bytes. A longer one is refused with an error.
- Text sorts by character number, so `Z` comes before `a`, unlike MySQL's default.
- Deleted rows are only marked. Their space is not reclaimed yet, and the file never gets smaller. An `UPDATE` writes a new row each time, so a row that changes often gets slow to find.
- A checksum finds damage. It cannot repair it.

## Credits

The buffer pool's two lists follow the idea in [MySQL's buffer pool](https://dev.mysql.com/doc/refman/8.4/en/innodb-buffer-pool.html). No code was copied.

The tree follows the usual design as described in Douglas Comer, [The Ubiquitous B-Tree](https://doi.org/10.1145/356770.356776) (1979).

[TeaVM](https://teavm.org) compiles the Java code for the browser.

## Licence

[MIT](LICENSE)
