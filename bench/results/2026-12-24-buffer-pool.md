# What does the buffer pool save?

**Most of the page traffic for inserts and popular rows. Almost nothing for a full scan or for random rows in a small pool, where it can even be slower.**

- Date: 24 December 2026
- Commit: `b001c14` with the pool, `4278061` without
- Machine: laptop, Intel Core i9-14900HX, 32 GB RAM, Windows 11, balanced power plan, plugged in
- Java: Temurin 25.0.5.1

The same program ran on both versions of the engine, on a real file: a table of 50,000 rows in 791 pages. Changes are saved at the end of each step, so waiting writes are counted where they belong.

## Page reads

| Work | No pool | 10 pages | 50 | 100 | 200 | 1,100 |
|---|---|---|---|---|---|---|
| Insert 50,000 rows | 49,999 | 0 | 0 | 0 | 0 | 0 |
| 100,000 lookups, 90% for 100 popular rows | 100,000 | 89,483 | 52,899 | 16,095 | 7,563 | 0 |
| 100,000 lookups, any row | 100,000 | 98,786 | 93,754 | 87,510 | 74,996 | 0 |
| 3 full scans | 2,373 | 2,352 | 2,277 | 2,184 | 1,998 | 0 |
| Delete 5,000 rows, in random order | 5,000 | 4,938 | 4,689 | 4,366 | 3,761 | 0 |

## Page writes

| Work | No pool | 10 pages | 50 | 100 | 200 | 1,100 |
|---|---|---|---|---|---|---|
| Insert 50,000 rows | 51,582 | 2,373 | 2,373 | 2,373 | 2,373 | 2,373 |
| Delete 5,000 rows, in random order | 5,000 | 4,943 | 4,705 | 4,397 | 3,826 | 791 |

Adding a page writes it twice while it is empty: once to make the file longer and once with its header. A third write saves its rows. That is why 791 pages need 2,373 writes.

## Hit rate

The share of page requests that did not need a read. Without a pool, every request is a read, so this is one minus the reads with the pool divided by the reads without.

| Work | 10 pages | 50 | 100 | 200 | 1,100 |
|---|---|---|---|---|---|
| Lookups, 90% for 100 popular rows | 10.5% | 47.1% | 83.9% | 92.4% | 100% |
| Lookups, any row | 1.2% | 6.2% | 12.5% | 25.0% | 100% |
| 3 full scans | 0.9% | 4.0% | 8.0% | 15.8% | 100% |
| Deletes in random order | 1.2% | 6.2% | 12.7% | 24.8% | 100% |

The pool of 1,100 pages holds the whole table, which was still in memory from the inserts. After a restart, each page would have to be read once. The few hits in the scans are pages left over from the step before.

## Where the pool does not help

- **Any row, small pool.** The hit rate is about the pool's share of the table. With 10 pages the lookups took longer than without a pool (463 ms against 405 ms), because the pool's own work saved almost no reads.
- **Popular rows, 10 pages.** 11% fewer reads and no time saved (400 ms against 396 ms).
- **Full scans of a table larger than the pool.** The pages kept are the wrong ones by the time the next scan starts.
- **Deletes spread over the whole table.** Each one changes a different page, so there is little to combine unless the whole table fits.

## About the times

They are in the raw output, but the counts are the result to trust. Windows keeps file pages in its own memory, so most of these reads probably never reached the disk, and a read here costs far less than on a cold one. Each time is the median of five runs in one session, one version after the other.

A crash is also part of the comparison. Without the pool, each finished change had been handed to Windows and survived if only Rowcast was killed. With the pool, changes since the last flush are lost until there is a log.

## Commands

From the project folder, with JDK 25 and git:

```
sh experiments/pool/before/run.sh
./gradlew :experiments:pool:measurePool
```

## Raw output

```
No pool, table of 791 pages
  Insert 50,000 rows                         reads    49,999  writes    51,582     310.2 ms
  100,000 lookups, 90% for 100 popular rows  reads   100,000  writes         0     395.6 ms
  100,000 lookups, any row                   reads   100,000  writes         0     404.8 ms
  3 full scans                               reads     2,373  writes         0      20.2 ms
  Delete 5,000 rows, in random order         reads     5,000  writes     5,000      48.6 ms

Pool of 10 pages, table of 791 pages
  Insert 50,000 rows                         reads         0  writes     2,373      29.1 ms
  100,000 lookups, 90% for 100 popular rows  reads    89,483  writes         0     400.0 ms
  100,000 lookups, any row                   reads    98,786  writes         0     463.2 ms
  3 full scans                               reads     2,352  writes         0      20.1 ms
  Delete 5,000 rows, in random order         reads     4,938  writes     4,943      43.9 ms

Pool of 50 pages, table of 791 pages
  Insert 50,000 rows                         reads         0  writes     2,373      22.4 ms
  100,000 lookups, 90% for 100 popular rows  reads    52,899  writes         0     219.6 ms
  100,000 lookups, any row                   reads    93,754  writes         0     389.5 ms
  3 full scans                               reads     2,277  writes         0      17.3 ms
  Delete 5,000 rows, in random order         reads     4,689  writes     4,705      41.4 ms

Pool of 100 pages, table of 791 pages
  Insert 50,000 rows                         reads         0  writes     2,373      21.1 ms
  100,000 lookups, 90% for 100 popular rows  reads    16,095  writes         0      79.2 ms
  100,000 lookups, any row                   reads    87,510  writes         0     369.5 ms
  3 full scans                               reads     2,184  writes         0      16.1 ms
  Delete 5,000 rows, in random order         reads     4,366  writes     4,397      34.1 ms

Pool of 200 pages, table of 791 pages
  Insert 50,000 rows                         reads         0  writes     2,373      20.1 ms
  100,000 lookups, 90% for 100 popular rows  reads     7,563  writes         0      46.7 ms
  100,000 lookups, any row                   reads    74,996  writes         0     330.6 ms
  3 full scans                               reads     1,998  writes         0      16.6 ms
  Delete 5,000 rows, in random order         reads     3,761  writes     3,826      30.2 ms

Pool of 1100 pages, table of 791 pages
  Insert 50,000 rows                         reads         0  writes     2,373      20.0 ms
  100,000 lookups, 90% for 100 popular rows  reads         0  writes         0      15.7 ms
  100,000 lookups, any row                   reads         0  writes         0      29.5 ms
  3 full scans                               reads         0  writes         0      10.8 ms
  Delete 5,000 rows, in random order         reads         0  writes       791       6.2 ms
```
