# Rowcast

[![CI](https://github.com/Pranav006svg/rowcast/actions/workflows/ci.yml/badge.svg)](https://github.com/Pranav006svg/rowcast/actions/workflows/ci.yml)

Rowcast is a SQL database being written from scratch in Java, with a small neural network that will help it choose faster query plans.

**In progress.** This is the first day. It cannot run SQL yet. What exists is the build, an in-memory page store, and an experiment showing that this kind of Java code can run inside a web page.

## Why

I've used MySQL since 10th standard and have made more than 50 databases with it, but I never knew what happened after I pressed Enter. I'm building my own database to find out.

## Try it

You need JDK 25. The second command also needs Node 24.

```
./gradlew build
./gradlew :experiments:browser:browserCheck
```

The first runs the tests. The second compiles the experiment to WebAssembly and fails if any answer differs from the JVM. On Windows, use `gradlew.bat`.

## What is here

- [`Storage`](engine/src/main/java/rowcast/storage/Storage.java) is the only way the engine reads or writes pages. The same engine can then use a disk on a computer and memory in a browser. [`MemoryStorage`](engine/src/main/java/rowcast/storage/MemoryStorage.java) is the memory version.
- [`experiments/browser`](experiments/browser) does database-shaped work on the JVM and in a browser, and compares the two.
- [The architecture](docs/ARCHITECTURE.md) describes the full design, most of which is not built yet.

## Results so far

The WebAssembly build gave the same answers as the JVM in Chromium, Firefox and WebKit. In Chromium it was 1.4 to 5.1 times slower, depending on the work. Compiling to JavaScript instead gave wrong results for the neural network, so Rowcast will not use it. [Numbers, machine and commands](bench/results/2026-12-22-browser.md).

## Credits

[TeaVM](https://teavm.org) compiles the Java code for the browser.

## Licence

[MIT](LICENSE)
