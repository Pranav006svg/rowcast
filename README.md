# Rowcast

[![CI](https://github.com/Pranav006svg/rowcast/actions/workflows/ci.yml/badge.svg)](https://github.com/Pranav006svg/rowcast/actions/workflows/ci.yml)

Rowcast is a SQL database being written from scratch in Java, with a small neural network that will help it choose faster query plans.

**In progress.** It cannot run SQL yet, only read it: a hand-written parser turns a statement into a tree or says exactly where the mistake is. Nothing runs that tree yet. The storage layer works from Java code: rows are stored in 4 KB pages in a real file, a buffer pool keeps a fixed number of those pages in memory, and B+ tree indexes find rows by key without reading the whole table. There is no crash recovery yet.

## Why

I've used MySQL since 10th standard and have made more than 50 databases with it, but I never knew what happened after I pressed Enter. I'm building my own database to find out.

## Try it

You need JDK 25. The third command also needs Node 24. On Windows, use `gradlew.bat`.

```
./gradlew -q :experiments:sql:parseExample
./gradlew build
./gradlew :experiments:browser:browserCheck
```

The first follows a statement from text to tokens to a tree. The second runs the tests. The third compiles the engine code, and an earlier experiment, to WebAssembly and fails if any answer differs from the JVM.

## What is here

- [`Parser`](engine/src/main/java/rowcast/sql/Parser.java) turns SQL text into a [tree](docs/ARCHITECTURE.md#reading-sql), with one method for each level of precedence and no library. It reads `CREATE TABLE`, `CREATE INDEX`, `INSERT` and `SELECT` with `WHERE`, `ORDER BY` and `LIMIT`. [`Tokenizer`](engine/src/main/java/rowcast/sql/Tokenizer.java) cuts the text into words, and [`SqlException`](engine/src/main/java/rowcast/sql/SqlException.java) draws the line and the `^`.
- [`Storage`](engine/src/main/java/rowcast/storage/Storage.java) is the only way the engine reads or writes pages. [`FileStorage`](engine/src/main/java/rowcast/disk/FileStorage.java) keeps them in a file and [`MemoryStorage`](engine/src/main/java/rowcast/storage/MemoryStorage.java) in memory, for the browser. Both pass the same tests. A file that is already open is refused, so two programs cannot overwrite each other.
- [`BufferPool`](engine/src/main/java/rowcast/storage/BufferPool.java) keeps pages in memory. A page in use cannot leave, and a changed page is written when it leaves, on flush or on close. [`EvictionOrder`](engine/src/main/java/rowcast/storage/EvictionOrder.java) picks the page to give up, so that a table scan does not push out the popular ones.
- [`Page`](engine/src/main/java/rowcast/storage/Page.java) lays out rows inside 4 KB. A row is found by page number and slot number, which stay the same when the row moves inside its page.
- [`BPlusTree`](engine/src/main/java/rowcast/index/BPlusTree.java) is an index: look up a key, or walk through a range in order. Several rows may have the same key. [`KeyFormat`](engine/src/main/java/rowcast/index/KeyFormat.java) turns values into bytes that sort correctly, and [`TreeChecker`](engine/src/main/java/rowcast/index/TreeChecker.java) reads a whole tree and fails if it breaks a rule.
- [`PageSpace`](engine/src/main/java/rowcast/storage/PageSpace.java) lets tables and indexes share one file. Every page names its type and its owner, and freed pages are used again.
- [`Pager`](engine/src/main/java/rowcast/storage/Pager.java) gives each page a checksum when it is written and checks it when it is read. A changed byte is reported as a damaged page, not returned as data.
- [`RowFormat`](engine/src/main/java/rowcast/row/RowFormat.java) turns integers, decimals, text, booleans, dates and nulls into bytes. Each row also stores which transaction created it and which deleted it. Transactions themselves do not exist yet.
- [`Trace`](engine/src/main/java/rowcast/trace/Trace.java) reports page reads and writes, what the buffer pool does with each page, row changes, each token and part of a statement, and every tree node that is visited, split or merged, as they happen.
- [`experiments/browser`](experiments/browser) runs the engine code, and other database-shaped work, on the JVM and as WebAssembly, and compares the two. CI does this in Node; `browsers.mjs` does it in Chromium, Firefox and WebKit.
- [`experiments/pool`](experiments/pool) compares ways to run the buffer pool and counts what it saves.
- [`experiments/tree`](experiments/tree) counts what the index saves, breaks the tree on purpose to see if the tests notice, and draws a small tree step by step.
- [`experiments/sql`](experiments/sql) shows a statement step by step, asks SQLite about precedence, and breaks the parser on purpose.
- [The architecture](docs/ARCHITECTURE.md) describes the full design, most of which is not built yet.

## Results so far

**The parser.** A mistake is shown where it is:

```
Line 1, column 13: expected an operator, a comma or FROM, but found FORM. Did you mean FROM?
SELECT name FORM students
            ^
```

20,000 random statements, each written in two ways, gave the same tree back. For 20,000 random conditions without brackets, SQLite gave the same answer when Rowcast's grouping was added as brackets. 33 mistakes put into the parser on purpose were [all caught](bench/results/2026-12-28-parser.md).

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

- The parser has no functions, `JOIN`, `LIKE`, `AS`, `UPDATE` or `DELETE` yet, and no `NOT NULL` or `PRIMARY KEY`. It stops at the first mistake and does not look for more.
- A crash loses every change made since the last flush, because changed pages wait in memory and there is no log yet.
- A crash can also break an index. A split changes several pages, and a crash can save some of them and not the others. The planned log will record a split as one change.
- A row must fit in one page: at most 4,056 bytes, including 18 bytes of its own bookkeeping. A larger one is refused with an error.
- An indexed value can take at most 650 bytes. A longer one is refused with an error.
- Text sorts by character number, so `Z` comes before `a`, unlike MySQL's default.
- Deleted rows are only marked. Their space is not reclaimed yet, and the file never gets smaller.
- A checksum finds damage. It cannot repair it.

## Credits

The buffer pool's two lists follow the idea in [MySQL's buffer pool](https://dev.mysql.com/doc/refman/8.4/en/innodb-buffer-pool.html). No code was copied.

The tree follows the usual design as described in Douglas Comer, [The Ubiquitous B-Tree](https://doi.org/10.1145/356770.356776) (1979).

[TeaVM](https://teavm.org) compiles the Java code for the browser.

## Licence

[MIT](LICENSE)
