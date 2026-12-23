# Rowcast

[![CI](https://github.com/Pranav006svg/rowcast/actions/workflows/ci.yml/badge.svg)](https://github.com/Pranav006svg/rowcast/actions/workflows/ci.yml)

Rowcast is a SQL database being written from scratch in Java, with a small neural network that will help it choose faster query plans.

**In progress.** It cannot run SQL yet. What works today is the bottom layer: rows are stored in 4 KB pages in a real file and come back the same after closing and reopening it. There is no cache, index or crash recovery yet.

## Why

I've used MySQL since 10th standard and have made more than 50 databases with it, but I never knew what happened after I pressed Enter. I'm building my own database to find out.

## Try it

You need JDK 25. The second command also needs Node 24.

```
./gradlew build
./gradlew :experiments:browser:browserCheck
```

The first runs the tests. The second compiles the page and row code, and an earlier experiment, to WebAssembly and fails if any answer differs from the JVM. On Windows, use `gradlew.bat`.

## What is here

- [`Storage`](engine/src/main/java/rowcast/storage/Storage.java) is the only way the engine reads or writes pages. [`FileStorage`](engine/src/main/java/rowcast/disk/FileStorage.java) keeps them in a file and [`MemoryStorage`](engine/src/main/java/rowcast/storage/MemoryStorage.java) in memory, for the browser. Both pass the same tests.
- [`Page`](engine/src/main/java/rowcast/storage/Page.java) lays out rows inside 4 KB. A row is found by page number and slot number, which stay the same when the row moves inside its page.
- [`Pager`](engine/src/main/java/rowcast/storage/Pager.java) gives each page a checksum when it is written and checks it when it is read. A changed byte is reported as a damaged page, not returned as data.
- [`RowFormat`](engine/src/main/java/rowcast/row/RowFormat.java) turns integers, decimals, text, booleans, dates and nulls into bytes. Each row also stores which transaction created it and which deleted it. Transactions themselves do not exist yet.
- [`Trace`](engine/src/main/java/rowcast/trace/Trace.java) reports page reads and writes, row inserts and row deletes as they happen.
- [`experiments/browser`](experiments/browser) runs the page and row code, and other database-shaped work, on the JVM and as WebAssembly, and compares the two. CI does this in Node; `browsers.mjs` does it in Chromium, Firefox and WebKit.
- [The architecture](docs/ARCHITECTURE.md) describes the full design, most of which is not built yet.

## Results so far

These numbers come from an experiment shaped like the engine, not the engine itself. The WebAssembly build gave the same answers as the JVM in Chromium, Firefox and WebKit. In Chromium it was 1.4 to 5.1 times slower, depending on the work. Compiling to JavaScript instead gave wrong results for the neural network, so Rowcast will not use it. [Numbers, machine and commands](bench/results/2026-12-22-browser.md).

## Limits today

- A row must fit in one page: at most 4,068 bytes, including 18 bytes of its own bookkeeping. A larger one is refused with an error.
- Deleted rows are only marked. Their space is not reclaimed yet.
- A checksum finds damage. It cannot repair it.

## Credits

[TeaVM](https://teavm.org) compiles the Java code for the browser.

## Licence

[MIT](LICENSE)
