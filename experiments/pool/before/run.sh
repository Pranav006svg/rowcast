#!/bin/sh
# Counts the page reads and writes of the engine as it was before the buffer pool, for the same
# work as MeasurePool. Run from the project folder. Needs JDK 25 and git.
set -e
commit=4278061
out=experiments/pool/build/before
rm -rf "$out"
mkdir -p "$out/source" "$out/classes"
git archive "$commit" engine/src/main/java | tar -x -C "$out/source"
find "$out/source" -name '*.java' > "$out/files.txt"
javac -d "$out/classes" "@$out/files.txt" \
    experiments/pool/src/main/java/rowcast/experiment/pool/PoolWork.java \
    experiments/pool/before/WithoutPool.java
java -cp "$out/classes" rowcast.experiment.pool.WithoutPool
