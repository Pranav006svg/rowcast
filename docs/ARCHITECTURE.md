# Rowcast architecture

Rowcast is a relational database built from scratch to understand how one works. It stores tables in pages, finds rows with B+ trees, runs SQL, survives crashes, and uses a small neural network to predict row counts for its query planner.

It is a learning project, not a replacement for a production database. Many good from-scratch databases exist. This one puts its effort into two things: showing every step as it happens, and testing honestly whether a learned estimate helps.

## One query, end to end

```
 SQL text
    |
 Parser -------- turns text into a tree
    |
 Binder -------- checks tables, columns and types
    |
 Planner ------- lists possible plans, picks the cheapest
    |      ^
    |      +---- row estimates: histogram or neural network
    |
 Executor ------ pulls rows through scan, filter, join, sort
    |
 Transactions -- decides which row versions this query may see
    |
 B+ tree ------- finds rows by key
    |
 Buffer pool --- keeps hot pages in memory
    |
 Pager + log --- pages on disk, changes logged first
```

Every layer emits trace events. The website is a player for those events.

## Decisions

**Java for the engine.** Readable, strongly typed, good profiling tools. The core uses only the standard library.

**The same engine in the browser.** The core is compiled to WebAssembly with TeaVM, so the public demo needs no server. Disk, clock and randomness sit behind interfaces; the browser version uses memory. [Tested on the first day](../bench/results/2026-12-22-browser.md): WebAssembly gave the same answers as the JVM, and compiling to JavaScript did not, so JavaScript is not used. In a browser that cannot run the WebAssembly build, the site plays recorded runs of the real engine and says so.

**Pages of 4 KB with slotted rows.** Rows can move inside a page without breaking references to them. [Details below](#inside-a-page).

**B+ tree, not a hash index.** It supports ranges and sorted reads as well as single lookups. [Details below](#the-b-tree).

**Write-ahead log.** A change reaches the log before its page reaches disk. After a crash, the engine replays the log. Nothing has to be undone: changes from a transaction that never committed are row versions that no query is allowed to see, and cleanup removes them later. [Details below](#recovery-after-a-crash).

**Snapshot isolation with row versions.** Readers do not block writers. Two transactions that change the same row conflict, and one is rolled back. Snapshot isolation still allows write skew; a test demonstrates it instead of hiding it.

**One statement at a time.** Transactions can overlap, but only between statements: the engine finishes one statement before it starts the next. This keeps the code simple and works in a browser tab. The cost is that one database cannot use several processor cores.

**Pull-based execution.** Each operator asks the one below for the next row. Simple to read, easy to trace, slower than batch execution.

**Cost-based planner.** Dynamic programming over join orders for small queries, a greedy method beyond that.

## Reading SQL

```
SELECT name FROM students WHERE age > 18 OR city = 'Chennai' AND active = true

SELECT
├─ column name
├─ table students
└─ WHERE
   └─ OR
      ├─ >
      │  ├─ column age
      │  └─ 18
      └─ AND
         ├─ =
         │  ├─ column city
         │  └─ 'Chennai'
         └─ =
            ├─ column active
            └─ TRUE
```

The text is first cut into tokens: words, numbers, texts and signs. The parser then builds a tree from them. It is written by hand, with one method for each kind of thing.

**Precedence is who calls whom.** The methods for expressions call each other from the loosest operator to the tightest: `OR`, `AND`, `NOT`, comparisons, plus and minus, times, a minus sign, and last a single value or a bracket. `or()` asks `and()` for each of its sides, so an `AND` is complete before the `OR` gets it. A bracket starts again at the top. Brackets are not in the tree, because its shape already says what they said.

**One token at a time.** The next token always decides what to do, so the parser never goes back and tries again. An error is therefore always about the first token that cannot be right.

**Errors say what would have been right.** Each time the parser looks for a token and does not find it, it writes that down, and forgets the list when it moves on. At an error, the list is the "expected" part of the message. A misspelled word is compared only with the words on that list, so `FORM` suggests `FROM` where a `FROM` can stand, and nothing where it cannot.

**Everything knows its place.** Each token and each part of the tree has its start and end in the text, counted as JavaScript counts, so the website can highlight it. A part's own brackets are not included.

**Limits.** Each bracket, `NOT` or minus sign makes the methods call each other once more, and Java's stack is limited. More than 200 inside each other are refused, and so are more than 399 operators in a row. A list after `IN` or `VALUES` can have any length.

**Only the form is checked here.** Whether a table or column exists, and whether a comparison of these types makes sense, is [the binder's job](#running-a-query).

Rejected:

- *A parser generator*, such as ANTLR. It would be a library in the engine, its messages are hard to make friendly, and writing the parser is part of the point.
- *One method with a table of precedence numbers.* It is shorter, but the rules are easier to follow as methods, and `BETWEEN 1 AND 2` needs its own code either way.
- *Going on after an error to find more.* The first message is exact. Later ones are often only results of the first.
- *`1 < x < 5`.* MySQL accepts it and compares true or false with 5. Rowcast refuses it and says why.

## Running a query

```
SELECT name, age + 1 FROM students WHERE city = 'Chennai' AND age > 18 ORDER BY age DESC LIMIT 1

4  stop after 1 row                                                  asks 3
3    work out name, age + 1                                          asks 2
2      sort by age DESC                                              asks 1 until it has every row
1        keep rows where age > 18                                    asks 0 until a row passes
0          read students through index by_city where city = 'Chennai'
```

**Each step asks the one below for one row.** The query starts at the top, and nothing is read before someone wants it. So a `LIMIT` stops the reading below it. A sort has to take every row before it can give its first, because the last row may belong at the top. It keeps them in memory. Groups and one side of a hash join do the same.

**Everything is checked before the first row is read.** The binder looks up each name and works out the type of each part. A number is not compared with a text, and `WHERE age` is refused, because a condition must be true or false. Parts without a column are worked out here, once. So a mistake is found even when the table is empty.

**True, false and unknown.** A comparison with null is unknown. `NOT` unknown is unknown, `AND` with a false side is false, `OR` with a true side is true, and `WHERE` keeps only what is true. That is why `age NOT IN (20, NULL)` never finds anything.

**When the index is used.** For now, if there is an index for a `column = value` that the whole `WHERE` depends on. A primary key goes first, since it finds at most one row. Costs come with the planner. Two traps are handled on the way: nulls are in the index too, but nothing equals null; and 2.0 must find the integer 2, which has a different key.

**An index must not hide an error.** In `WHERE age + 1 > 0 AND id = 5`, the sum can be too large in some other row. A scan would report that, and an index on `id` would never look there. So conditions run from left to right, and an index is used only if no condition before it can fail. Without an `ORDER BY`, though, the order of the rows may depend on how they were found, and with it which rows a `LIMIT` keeps.

**A change is collected, checked, and only then written.** `INSERT`, `UPDATE` and `DELETE` first work out all new rows in memory and look for nulls, sizes and duplicate keys. Two things follow. A statement that breaks a rule has changed nothing, however many rows it has. And an `UPDATE` has finished looking before it writes, so it cannot find its own new rows and raise a salary twice. The cost is memory for every changed row.

**A primary key is checked at the end of the statement.** `UPDATE t SET id = id + 1` works, although each new id still belongs to the next row for a moment. MySQL and SQLite check after each row and can refuse it.

**An update writes a new row.** The old version is marked as deleted, and the new one gets an entry in every index, even if the indexed column did not change. Entries of old versions stay until cleanup, so every lookup checks that the row is still there. A row that is updated a thousand times is slow to find until cleanup exists.

### Joining tables

```
SELECT s.name, m.mark FROM students s LEFT JOIN marks m ON s.id = m.student

3  work out name, mark
2    left join with a hash table on s.id = m.student
0      read all of students
1      read all of marks
```

A joined row is the row of the left table with the row of the right table behind it. A third table joins that result, so `n` tables need `n - 1` joins, in the order they were written. There are three ways to find the partners of a left row:

- **[Nested loop](../engine/src/main/java/rowcast/query/NestedLoopJoin.java):** read the whole right table again for every left row. It works for any condition and stores nothing.
- **[Hash join](../engine/src/main/java/rowcast/query/HashJoin.java):** read the right table once and store its rows in memory under the joined column. Then look up each left row. It needs a `column = column`.
- **[Index join](../engine/src/main/java/rowcast/query/IndexJoin.java):** look up each left row in an index of the right table. It needs a `column = column` and an index there.

**The rule, for now.** A hash join if `ON` has a `column = column`, otherwise a nested loop. A hash join reads each table once, so its worst case is limited, and the engine does not know yet how many rows are on the left. An index join is far better for a few rows and far worse for many: [the measurements](../bench/results/2026-12-30-joins.md). The planner will choose by cost.

**All three must give the same rows and the same errors.** Null never fits null, although the index holds nulls and a hash table could. 2 fits 2.0, so numbers that are equal are stored under the same key. And as with an index in `WHERE`, only conditions that stand before any condition that can fail may be used to skip pairs. Otherwise a hash join could hide an error that a nested loop reports.

**`ON` and `WHERE` are different for a `LEFT JOIN`.** `ON` decides who is a partner. If nobody is, the left row is kept with nulls. `WHERE` comes after all joins and can remove that row again. It is not moved below the joins yet, so a join of two large tables does all its work before `WHERE` drops a row.

### Groups

**One row for each group.** Rows with the same keys share an entry in a hash table, which holds the keys and a running result for each function. The rows themselves are not kept. After that step a row consists of the keys and the results, and `HAVING`, `ORDER BY` and `SELECT` can use only those. So a column that is neither grouped nor inside a function has no single value, and it is refused.

**Nulls and empty tables.** All nulls are one group, although null does not equal null: that is SQL's rule. `COUNT(*)` counts rows, and all other functions skip nulls. Without `GROUP BY` there is always one row, so the count of an empty table is 0 and its sum is null. With `GROUP BY`, no rows make no groups.

**A result must not depend on the order of the rows**, because that depends on how they were joined. So a sum may be too large for an integer on the way, and only the end has to fit. And of 1.5 and 1.50, which are equal, a group always shows the shorter one.

Rejected:

- *Letting a forced way to join fail* if it is impossible. The rule decides instead, and the shell says why.
- *Allowing columns that are not grouped*, as SQLite does. It picks the value of some row.
- *A short name for a column without `AS`.* In `SELECT name city FROM t`, a forgotten comma would be taken for a name.
- *`RIGHT JOIN`.* Swapping the tables does the same. It is refused with that advice, because `a RIGHT JOIN b` would otherwise be a normal join with `a` renamed to `RIGHT`.
- *Sorting before grouping.* It needs less memory if the rows come in order already, but a sort in memory saves nothing.

### Rejected for all queries

- *Marking rows with a statement number*, so that an `UPDATE` can write while it scans and skip its own rows. It needs no memory, but the primary key could not be checked before writing. Row versions may make it possible later.
- *Turning an integer that is too large into a fraction*, as SQLite does. It loses digits without saying so. Rowcast stops with an error.
- *Comparing texts with numbers.* MySQL turns `'abc'` into 0. Rowcast refuses, and says how to write it.

Where the answers differ from SQLite's on purpose: [in general](../bench/results/2026-12-29-queries.md#where-the-rules-differ), and [in joins and groups](../bench/results/2026-12-30-joins.md#the-same-rows-as-sqlite).

## Inside a page

```
 byte 0        36                                                4096
 | header | slot 0 | slot 1 | ->    free space    <- | row 1 | row 0 |
```

The slot list grows forward and rows grow backward. A slot holds the start and length of its row. A row's address is its page number and slot number, so the engine can slide rows together to close gaps and only the slots change.

**A slot is reused only when nothing points to it.** An index entry holds a row's address. If a row were removed and its slot given to a new row while an old index entry still pointed there, a search for the old key would return the new row: a wrong answer with no error. So cleanup first removes every index entry for a dead row version, in every index on the table, and only then frees its slot. The log keeps the same order, so a crash between the two steps leaves a slot that is still taken, never an entry that points to the wrong row.

The 36-byte header holds a checksum, the page's own number, the log position of its last change, the number of slots, where the rows start, how many bytes removed rows left behind, and [who the page belongs to](#sharing-one-file). The page number catches a good page written to the wrong place, which a checksum alone would not.

**Why the header has a log position before there is a log.** It takes 8 bytes, and adding it later would change every file. Two rules below need it. Before writing a page to the data file, the engine must know how far the log has to be flushed. And it must know whether a page has already been copied to the log since the last checkpoint, even if the page has left memory and been read again. Both questions are answered by the position of the page's last change. Until the log exists, the field is zero.

**What a row costs.** Each row has 18 bytes of its own: the transaction that created it (8), the one that deleted it (8) and the number of values (2). Eight-byte transaction numbers never run out, so there is no wraparound to manage; four bytes would save space but need that work. Each value starts with one byte naming its type, so a row can be read without its table's definition. That costs more than MySQL's approach of one bit per nullable column.

**No row larger than a page.** A row of more than 4,056 bytes is refused. MySQL moves long values to overflow pages; Rowcast does not.

## Sharing one file

Tables and indexes live in the same file, so each needs a way to know its own pages.

```
 page 0        page 1         page 2         page 3        page 4         page 5
 file          table A        index on A     table A       free           free
 free: 4       next: 3        (root)         next: none    next: 5        next: none
               last: 3
```

**A table is a chain of pages.** Each page points to the next, and the first also names the last, where new rows go. **A tree is known by its root**, which never moves. So one page number is enough to find a table or an index again, and the catalog only has to store that number.

**The catalog is a table too.** It has a row for each table, column and index, with their first page or root. Its own first page is written in page 0, so everything can be found from there. It is read once, when the file is opened. Names keep their spelling, and capitals from A to Z make no difference when they are compared.

**Every page names its type and its owner.** The owner is the first page of its table or the root of its tree. Asking for a page means saying what it should be, so a wrong page number is an error and not a wrong answer. It also means a file with a broken chain could still be sorted out page by page.

**Free pages form a list** that starts in page 0. A new page is taken from there before the file grows. The file never shrinks.

Not chosen:

- *One file for each table and index*, as MySQL does by default. Ownership is free, but the log, the checkpoint and the browser version would all have to handle many files.
- *A map of which page belongs to whom*, in pages of its own. A scan could then read ahead, and one damaged page would not hide the ones after it. It is more code and one more thing to keep correct in a crash.
- *Only an owner in each page, without a chain.* Then a scan of a small table would have to read the whole file.

The cost of the chain is that a scan learns the next page only after reading this one.

## The B+ tree

```
                         [ 70 ]                               root
                 /                   \
            [ 40 ]                    [ 100 130 ]             keys that show the way
           /      \                  /     |     \
 [10 20 30] -> [40 50 60] -> [70 80 90] -> [100 110 120] -> [130]     leaves: key and row address
```

Only leaves hold rows' addresses, all leaves are equally deep, and each points to the next. A lookup reads one page per level. A range scan finds its first key and then follows the links.

**The root keeps its page number.** When the root is full, its contents move into two new pages and the root becomes their parent. When only one child is left, that child's contents move back up. Nobody who stored the root's number has to be told.

**Keys are compared as plain bytes.** Each value is turned into bytes that sort like the value: integers and dates with the sign bit flipped, decimals as exponent and digits without trailing zeros, so 1.5 and 1.50 are the same key. The tree does not need to know about types. Nulls come first. An integer and a decimal are different kinds and do not mix, so a searched value must first be converted to the column's type. Text sorts by character number.

**Equal keys are ordered by row address.** Each entry is therefore unique, and one row can be removed without looking through all others with the same key.

**Splits, borrowing and merging.** A full node is cut in the middle, with one exception below. A node that falls below a third takes entries from a neighbour, or merges with it if both fit in one page. A third and not a half, so that a node that has just been split is not merged again after a few deletes. Keys have different lengths, so "full" is counted in bytes. A key can take 650 bytes, so six of the longest fit in a node and a split always leaves two nodes that are full enough.

**Keys in order: the last leaf stays full.** An id that grows with every row always adds the highest key. Cutting the last leaf in the middle would leave its left half behind, half empty, for good. So when the new key is the highest in the index and the last leaf is full, that leaf stays as it is and the new key starts the next one alone. In the picture, 130 did that. All other splits, also of the nodes above, stay in the middle.

The last leaf may therefore hold less than a third, down to a single key. It is left alone until it is empty, and then it merges with its left neighbour. No other leaf can end up that empty, because the last leaf only gets a leaf to its right when it is full. [Measured](../bench/results/2026-12-28-end-split.md): half the pages for keys in order.

What was given up: full leaves have no room, so each one splits as soon as a key is added between the others. Adding and deleting one key at the edge of a full last leaf makes and removes a leaf each time. And keys that arrive only almost in order gain little.

**One page at a time.** Every step copies what it needs, lets the page go and asks for the next, so the tree works even in a pool of one page. This is possible because only one statement runs at a time. Databases that run many at once have to hold the pages on the way down.

**A cursor survives changes.** Cleanup will remove entries while it scans. The cursor sees that the tree has changed and searches again for the place after the last entry it returned.

**Known weakness.** Keys that arrive from high to low, or almost in order, still leave leaves about half empty. **Until there is a log, a crash or a disk error in the middle of a split can break the tree.**

## The buffer pool

A fixed number of frames, each holding one page. All other code asks the pool for pages; nothing else can read or write one.

**Pinned while in use.** Asking for a page pins it, and a pinned page cannot leave. The caller gets a handle that Java releases by itself at the end of a `try` block, also after an error. A forgotten handle is named by the next flush or close. If every page is pinned, the request fails with an error that lists them. A table scan copies the rows of a page and releases it before anyone sees them, so a slow reader holds nothing.

**Changed pages wait.** A changed page is marked and stays in memory. It is written when it is evicted, on flush, or on close. Code that changes a page and forgets to mark it is caught, because a page that claims to be unchanged must still have its old checksum.

**Which page leaves.** A page that has just been loaded is on trial, and pages on trial leave first. If it is asked for again after another page was loaded, it moves to the main list. A scan wants each page only once, so scanned pages push out each other and not the popular ones. MySQL does this with a waiting time of one second; counting loads needs no clock and repeats exactly. [Compared with LRU and clock](../bench/results/2026-12-24-eviction.md), it needed clearly fewer reads when whole pages were scanned between lookups. LRU was slightly better in a few cases, such as popular rows that keep changing.

**Ready for the log.** Changed pages reach storage through one method, `writeBack`. When the log exists, it is flushed there first. **Until then, a crash loses every change since the last flush**, including changes the caller was told had worked, and can leave some changed pages saved and others not.

**One program at a time.** Two programs with their own pools would overwrite each other's changes, so the file is locked while it is open. The operating system drops the lock when a program ends, even if it was killed.

## Recovery after a crash

Two files matter: the data file, made of pages, and the log. Every log record carries a checksum.

### Which transactions committed?

A transaction is committed when its commit record is complete in the log and the log has been flushed to disk. `COMMIT` reports success only after that flush.

Each row version stores the number of the transaction that created it and, if it was deleted, the one that deleted it. To judge those numbers, the engine keeps one short list: transactions that have **not** committed but may have left versions in pages. A number that has been used and is not on the list is committed.

A checkpoint saves this list and the next unused transaction number. After a crash, the engine:

1. loads the list and the number from the last complete checkpoint;
2. reads the log forward from there, adding each transaction it meets to the list and taking it off when it finds its commit record;
3. stops at the first record that is incomplete or fails its checksum, which is where the crash cut the log;
4. treats every transaction still on the list as rolled back, and continues numbering above the highest number seen.

Example: transaction 7 adds a row and commits. Transaction 8 adds a row, and the power fails before its commit record is flushed. Both rows may be in the data file. After recovery 8 is on the list and 7 is not, so queries see only the row from 7. Cleanup removes the versions 8 created and clears its delete marks, then takes 8 off the list.

If the crash comes after the flush but before the client hears back, the transaction is committed even though the client was never told.

### How is a half-written page repaired?

A 4 KB page is not always written in one go. A power cut can leave the first half new and the second half old. The page's checksum shows the damage but cannot fix it, and replaying a small change on top of a damaged page would not help.

So the first time a page changes after a checkpoint, the log stores a copy of the **whole page** with that change made. Later changes to the page, until the next checkpoint, are logged as small records. Recovery puts the logged copy back without trusting what is in the data file, then applies the later records in order. Doing this twice gives the same result, so a crash during recovery is safe.

Three rules make this work:

- **Log first.** A page goes to the data file only after the log records for its changes are flushed.
- **A checkpoint counts only when it is finished.** Between two statements, the engine writes all changed pages, flushes the data file, and only then records the checkpoint. Until that moment the old checkpoint and its log are kept. The checkpoint's position is stored in two places, written in turn, so a torn write can spoil only the newer one.
- **One record for one change.** A B+ tree split touches several pages and is logged as a single record. It is replayed completely or not at all, so a crash cannot leave half a split. The record also covers the pages taken from or returned to the list of free pages.

If a page fails its checksum and the log has no copy of it, the crash did not cause it. The engine reports the damaged page and does not guess.

The cost is a larger log just after each checkpoint. MySQL's InnoDB solves the same problem by writing each page twice, first to a separate area called the doublewrite buffer. Copies in the log need no second area, and recovery reads the log anyway.

## The learned estimator

A planner must guess how many rows a filter or join returns. Classic engines use histograms and assume columns are independent. Real columns are not: city and pincode move together, so the guess can be wrong by orders of magnitude.

- **Model:** a small network over the query's tables, joins and filters. Trained in PyTorch, exported as plain weights, and run by a short Java class, so it also works in the browser.
- **Training data:** generated queries whose true row counts come from running them.
- **Compared with:** histograms, sampling, and the true counts as an upper limit.
- **Reported:** q-error (how many times too high or low), at the median and the tail; whether the chosen plan changed; total run time including the time spent predicting.
- **Kept honest by:** test queries with templates never seen in training, a second dataset, and a check on what happens after the data changes.
- **Safety:** estimates only affect which plan runs. If the model is missing or far outside its training range, histograms take over.

The result may be that the model barely helps. That is still a result, and it will be published.

## English to SQL

A small local model turns a question into SQL. The engine parses it, checks it against the schema and runs it read-only. It is measured on the part of a public benchmark that this SQL dialect supports, by comparing results and not text. The coverage is stated beside the score. The public site uses saved examples; live use needs a local model.

## Supported SQL

`CREATE TABLE`, `CREATE INDEX`, `INSERT`, `UPDATE`, `DELETE`, `SELECT` with `WHERE`, `JOIN`, `GROUP BY`, `HAVING`, `ORDER BY`, `LIMIT`, `BEGIN`, `COMMIT`, `ROLLBACK`, `EXPLAIN`. Types: integer, decimal, text, boolean, date, null.

Working today: `CREATE TABLE` with `NOT NULL` and a `PRIMARY KEY` on one column, `CREATE INDEX` on one column, `INSERT`, `UPDATE`, `DELETE`, and `SELECT` with `JOIN`, `LEFT JOIN`, `WHERE`, `GROUP BY`, `HAVING`, `ORDER BY`, `LIMIT` and the functions `COUNT`, `SUM`, `AVG`, `MIN` and `MAX`. The rest is not built yet.

Two integers divide to an integer, as in SQLite and PostgreSQL: `7 / 2` is 3, where MySQL gives 3.5. Dividing by zero gives null. Decimals are exact, and a division keeps 20 digits after the point. Names that need it stand in double quotes, and texts in single quotes. MySQL normally takes both for texts.

Not planned: views, triggers, stored procedures, foreign-key cascades, users and permissions, replication.

## How it is checked

- Random operations on the B+ tree compared with a sorted map.
- Random statements written from a tree and parsed again, which must give the same tree; random and damaged text, which must give a tree or a clean error; and [SQLite asked](../bench/results/2026-12-28-parser.md) whether it groups operators in the same way.
- [Random queries and changes](../bench/results/2026-12-29-queries.md) compared with SQLite, with an index and without.
- [Random joins and groups](../bench/results/2026-12-30-joins.md#the-same-rows-as-sqlite) compared with SQLite, joined in all three ways.
- The public `sqllogictest` suite, with skipped cases counted by reason.
- Repeated kills during writes, then a check that every confirmed commit survived and no unfinished one can be seen.
- A fake disk that loses writes that were not flushed and leaves pages half written, as a power cut can. Killing the program alone does not test this.
- Overlapping transactions checked against the isolation level it claims.

## The website

- **Playground:** type SQL, see results, and scrub through pages, tree path and join flow.
- **Tree view:** insert and watch nodes split and merge.
- **Crash view:** stop the engine mid-transaction and watch recovery.
- **Estimates:** predicted against actual rows for each step, histogram beside model.
- **Results:** tests, speed next to SQLite, and known weaknesses.

### How the player works

The player has three parts. The first two are plain functions with no page around them, so they are tested without a browser.

- **State from events.** The picture at any moment is worked out again from the first event, so going back is as exact as going forward. The page draws nothing that is not in the recording. Each step of the plan says which part of the SQL it comes from, and that is what gets marked.
- **A map laid out from the plan.** Each table is a line, and joined tables run side by side, because a joined row carries the columns of each. No query has its own drawing. Tests lay out 1 to 8 tables, with and without `GROUP BY`, wide and for a phone, and check that nothing covers anything else. Each step has free space for a forecast, which stays empty until the planner can make one.
- **The page**, which shows the map, the SQL, the result and the memory for one moment.

One query can send thousands of events, so the player moves in stops. A stop is a row read with everything that happened to it, one move of a row, or a single event; the visitor chooses. No event is skipped: the counts include all of them, and the page says how many events became how many stops. A recording keeps at most 12,000 events. If a run had more, the page says so and shows the result of the whole run.

Given up: working out each moment from the start costs more than keeping copies, and recordings are limited partly for that reason. Plans where the right side of a join is itself a join would need a new layout; the planner does not make them today.

**Fast-forward.** When more than a few rows in a row all go the same way, as the 1,200 members of one example do, Play shows the first ones, hurries through the middle and slows down for the last ones. The page says that it does, how many times as fast, and for which rows. Every row is still counted, and Next still goes one stop at a time.

### Live in the browser

A visitor's SQL runs in their own browser, in a worker beside the page, on a library in memory that only they have. No SQL leaves the browser.

- **Limits.** A trace listener counts while a statement runs and stops it at 5 seconds, 50,000 rows held, 10 million characters of rows, or 1,000 pages. A statement may have 5,000 characters. Each limit has its own sentence on the screen. A statement that was stopped leaves no change: the pages are copied before each statement and put back.
- **Stop.** A busy worker cannot hear a message. Shared memory would solve that, but it needs headers that GitHub Pages cannot send. So Stop ends the worker and starts a new one with the pages as they were after the last finished statement. If the engine does not answer for 10 seconds, the page does the same by itself.
- **Errors.** The engine says where the mistake is, and the page marks that place. SQL, names and data are always written as text, never as HTML.
- **Without WebAssembly**, or if the engine does not load, the page plays the recorded runs and says that they are recordings. Tests run with WebAssembly turned off.
- **The same answers.** `liveCheck` runs each example in the WebAssembly build and compares it, event by event, with what the JVM recorded.

Given up: copying the pages before each statement takes time and memory, which is fine for a library of 44 pages and would not be for a large database.

### Publishing

GitHub Actions builds the engine, tests it, puts it into the site, tests the site in three browsers, and then publishes exactly those files to GitHub Pages. If any check fails, nothing is published. The site lives under `/rowcast/`, and the tests serve it under the same path, so a wrong path fails before it is online.

Next.js and TypeScript, hosted free. Keyboard use, reduced motion, small screens and strong contrast are requirements.
