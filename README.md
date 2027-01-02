# Rowcast

[![CI](https://github.com/Pranav006svg/rowcast/actions/workflows/ci.yml/badge.svg)](https://github.com/Pranav006svg/rowcast/actions/workflows/ci.yml)

Rowcast is a SQL database I built from scratch in Java. You can type SQL on its web page and watch the engine move every row.

**[Try it in your browser](https://pranav006svg.github.io/rowcast/)**. There is nothing to install.

![A query with two joins on the site: rows move along coloured lines, one line for each table, and the result appears at the end](docs/rowcast.gif)

*The query on the first page. The middle of the recording is sped up.*

**In progress.** Transactions, crash recovery and a small neural network that will help to choose faster query plans are not built yet.

## Why

I've used MySQL since 10th standard and have made more than 50 databases with it, but I never knew what happened after I pressed Enter. I'm building my own database to find out.

## Try it

Open [the site](https://pranav006svg.github.io/rowcast/), choose an example or write your own SQL, and press Run. You get a small made-up library of your own: change it, break it, and press Reset.

There is also a command-line shell, which keeps its data in a file. You need JDK 25. On Windows, use `gradlew.bat` and `rowcast.bat`.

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

To run the site on your own machine, you also need Node 24 and pnpm 12. Then open http://localhost:3000/rowcast:

```
./gradlew :browser:forSite
cd site
pnpm install
pnpm dev
```

To run the tests: `./gradlew build`. `./gradlew :browser:liveCheck` fails if the engine in the browser answers an example in another way than the one on the JVM.

## How a query travels

```mermaid
flowchart TD
    SQL([Your SQL]) --> Parser["Parser<br>text to a tree"]
    Parser --> Binder["Binder<br>checks names and types"]
    Binder --> Planner["Planner<br>stacks up the steps"]
    Planner --> Steps["Steps<br>one row at a time"]
    Steps --> Tree["B+ tree<br>finds rows by key"]
    Steps --> Pool["Buffer pool<br>keeps pages in memory"]
    Tree --> Pool
    Pool --> Storage[("Storage<br>a file, or memory in the browser")]
    Steps --> Rows([Your rows])
    Steps -.->|events| Site["The site draws<br>what happened"]
```

- **SQL to a tree.** [`Tokenizer`](engine/src/main/java/rowcast/sql/Tokenizer.java) cuts the text into words and [`Parser`](engine/src/main/java/rowcast/sql/Parser.java) turns them into a [tree](docs/ARCHITECTURE.md#reading-sql), without a library. [`SqlException`](engine/src/main/java/rowcast/sql/SqlException.java) knows the place of a mistake.
- **Checks and a plan.** [`Binder`](engine/src/main/java/rowcast/query/Binder.java) checks everything before the first row is read, with the tables that [`Catalog`](engine/src/main/java/rowcast/catalog/Catalog.java) remembers. [`Planner`](engine/src/main/java/rowcast/query/Planner.java) makes the steps.
- **Steps.** Each [`Step`](engine/src/main/java/rowcast/query/Step.java) asks the one below for [one row at a time](docs/ARCHITECTURE.md#running-a-query). There are [three ways to join](docs/ARCHITECTURE.md#joining-tables) in [`Joins`](engine/src/main/java/rowcast/query/Joins.java), [groups](docs/ARCHITECTURE.md#groups) in [`Group`](engine/src/main/java/rowcast/query/Group.java), and [`Change`](engine/src/main/java/rowcast/query/Change.java) checks a whole `INSERT`, `UPDATE` or `DELETE` before it writes a row.
- **Index.** [`BPlusTree`](engine/src/main/java/rowcast/index/BPlusTree.java) looks up a key or walks through a range in order. [`TreeChecker`](engine/src/main/java/rowcast/index/TreeChecker.java) reads a whole tree and fails if it breaks a rule.
- **Memory.** [`BufferPool`](engine/src/main/java/rowcast/storage/BufferPool.java) keeps pages in memory, and [`EvictionOrder`](engine/src/main/java/rowcast/storage/EvictionOrder.java) picks the one to give up, so that a full scan does not push out the popular ones.
- **Pages.** [`Page`](engine/src/main/java/rowcast/storage/Page.java) lays out rows inside 4 KB, [`RowFormat`](engine/src/main/java/rowcast/row/RowFormat.java) turns values into bytes, and [`Pager`](engine/src/main/java/rowcast/storage/Pager.java) gives each page a checksum. [`Storage`](engine/src/main/java/rowcast/storage/Storage.java) is the only way to a [file](engine/src/main/java/rowcast/disk/FileStorage.java) or to [memory](engine/src/main/java/rowcast/storage/MemoryStorage.java).
- **Events.** Every layer reports what it does through [`Trace`](engine/src/main/java/rowcast/trace/Trace.java). [`state.ts`](site/lib/state.ts) works out each moment from these events alone, and [`layout.ts`](site/lib/layout.ts) draws the map from the plan, so [no query has its own drawing](docs/ARCHITECTURE.md#how-the-player-works).
- **In the browser.** [`Session`](browser/src/main/java/rowcast/browser/Session.java) gives each visitor a library and [stops what takes too long](docs/ARCHITECTURE.md#live-in-the-browser). It is the same engine, compiled to WebAssembly.

The [experiments](experiments) measure all this and put mistakes into the code on purpose to see if the tests notice. [The architecture](docs/ARCHITECTURE.md) describes the full design, also the parts that are not built yet.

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

**The site.** A first visit downloads about 445 kB, 231 kB of it the engine. The first query was on the map after 1.1 to 1.3 seconds on a normal mobile connection and 3.5 to 3.8 seconds on a slow one. This was measured in three browsers on a fast laptop with a slowed-down connection, not on a phone. [All times and the command](bench/results/2027-01-02-site.md).

**WebAssembly.** An early experiment shaped like the engine gave the same answers as the JVM in Chromium, Firefox and WebKit. In Chromium it was 1.4 to 5.1 times slower, depending on the work. Compiling to JavaScript instead gave wrong results for the neural network, so Rowcast does not use it. [Numbers, machine and commands](bench/results/2026-12-22-browser.md).

## Three decisions

- **One row at a time.** Each step asks the one below for its next row. That is easy to read and to draw, and a `LIMIT` stops the work early. Given up: speed, because handling many rows at once is faster.
- **One statement at a time.** The engine finishes one statement before it starts the next, so it can run in a browser tab and needs no locks inside. Given up: one database cannot use several processor cores.
- **A full scan may not fill the memory.** New pages wait in a second list until they are used again, as in MySQL. Given up: some simplicity, and in a few cases the usual rule [was slightly better](bench/results/2026-12-24-eviction.md).

## Limits today

- On the site, a statement may run for 5 seconds, hold 50,000 rows and have 5,000 characters, and the page says so when a limit is reached. The map shows the first 12,000 events of a run. Everything is gone when the tab is closed.
- A browser without WebAssembly gets six recorded runs, labelled as recordings. The site has been tested in Chromium, Firefox and WebKit at phone sizes, but not yet on a real phone.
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
