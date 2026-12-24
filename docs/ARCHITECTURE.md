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

**B+ tree, not a hash index.** It supports ranges and sorted reads as well as single lookups.

**Write-ahead log.** A change reaches the log before its page reaches disk. After a crash, the engine replays the log. Nothing has to be undone: changes from a transaction that never committed are row versions that no query is allowed to see, and cleanup removes them later. [Details below](#recovery-after-a-crash).

**Snapshot isolation with row versions.** Readers do not block writers. Two transactions that change the same row conflict, and one is rolled back. Snapshot isolation still allows write skew; a test demonstrates it instead of hiding it.

**One statement at a time.** Transactions can overlap, but only between statements: the engine finishes one statement before it starts the next. This keeps the code simple and works in a browser tab. The cost is that one database cannot use several processor cores.

**Pull-based execution.** Each operator asks the one below for the next row. Simple to read, easy to trace, slower than batch execution.

**Cost-based planner.** Dynamic programming over join orders for small queries, a greedy method beyond that.

## Inside a page

```
 byte 0        24                                                4096
 | header | slot 0 | slot 1 | ->    free space    <- | row 1 | row 0 |
```

The slot list grows forward and rows grow backward. A slot holds the start and length of its row. A row's address is its page number and slot number, so the engine can slide rows together to close gaps and only the slots change.

**A slot is reused only when nothing points to it.** An index entry holds a row's address. If a row were removed and its slot given to a new row while an old index entry still pointed there, a search for the old key would return the new row: a wrong answer with no error. So cleanup first removes every index entry for a dead row version, in every index on the table, and only then frees its slot. The log keeps the same order, so a crash between the two steps leaves a slot that is still taken, never an entry that points to the wrong row.

The 24-byte header holds a checksum, the page's own number, the log position of its last change, the number of slots, where the rows start and how many bytes removed rows left behind. The page number catches a good page written to the wrong place, which a checksum alone would not.

**Why the header has a log position before there is a log.** It takes 8 bytes, and adding it later would change every file. Two rules below need it. Before writing a page to the data file, the engine must know how far the log has to be flushed. And it must know whether a page has already been copied to the log since the last checkpoint, even if the page has left memory and been read again. Both questions are answered by the position of the page's last change. Until the log exists, the field is zero.

**What a row costs.** Each row has 18 bytes of its own: the transaction that created it (8), the one that deleted it (8) and the number of values (2). Eight-byte transaction numbers never run out, so there is no wraparound to manage; four bytes would save space but need that work. Each value starts with one byte naming its type, so a row can be read without its table's definition. That costs more than MySQL's approach of one bit per nullable column.

**No row larger than a page.** A row of more than 4,068 bytes is refused. MySQL moves long values to overflow pages; Rowcast does not.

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
- **One record for one change.** A B+ tree split touches several pages and is logged as a single record. It is replayed completely or not at all, so a crash cannot leave half a split.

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

Not planned: views, triggers, stored procedures, foreign-key cascades, users and permissions, replication.

## How it is checked

- Random operations on the B+ tree compared with a sorted map.
- Random queries compared with SQLite.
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

Next.js and TypeScript, hosted free. Keyboard use, reduced motion, small screens and strong contrast are requirements.
