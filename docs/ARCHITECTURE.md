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

**Java for the engine.** Readable, strongly typed, good profiling and concurrency tools. The core uses only the standard library.

**The same engine in the browser.** The core is compiled for the browser with TeaVM, so the public demo needs no server. Disk, clock and randomness sit behind interfaces; the browser version uses memory. This is tested before anything else is built. If it does not work well enough, the site replays recorded traces from the real engine and says that it does.

**Pages of 4 KB with slotted rows.** Rows can grow and move inside a page without breaking references to them.

**B+ tree, not a hash index.** It supports ranges and sorted reads as well as single lookups.

**Write-ahead log.** A change reaches the log before its page reaches disk. After a crash, the engine replays the log. Nothing has to be undone: changes from a transaction that never committed are row versions that no query is allowed to see, and cleanup removes them later.

**Snapshot isolation with row versions.** Readers do not block writers. Two transactions that change the same row conflict, and one is rolled back. Snapshot isolation still allows write skew; a test demonstrates it instead of hiding it.

**One statement at a time.** Transactions can overlap, but only between statements: the engine finishes one statement before it starts the next. This keeps the code simple and works in a browser tab. The cost is that one database cannot use several processor cores.

**Pull-based execution.** Each operator asks the one below for the next row. Simple to read, easy to trace, slower than batch execution.

**Cost-based planner.** Dynamic programming over join orders for small queries, a greedy method beyond that.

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
- Concurrent transactions checked against the isolation level it claims.

## The website

- **Playground:** type SQL, see results, and scrub through pages, tree path and join flow.
- **Tree view:** insert and watch nodes split and merge.
- **Crash view:** stop the engine mid-transaction and watch recovery.
- **Estimates:** predicted against actual rows for each step, histogram beside model.
- **Results:** tests, speed next to SQLite, and known weaknesses.

Next.js and TypeScript, hosted free. Keyboard use, reduced motion, small screens and strong contrast are requirements.
