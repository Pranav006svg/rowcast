#!/bin/sh
# Runs MeasureTree on the engine as it was before the last leaf could stay full, to compare the
# two. Run from the project folder. Needs JDK 25 and git.
set -e
commit=b35cfe4
out=experiments/tree/build/before
rm -rf "$out"
mkdir -p "$out/source" "$out/classes"
git archive "$commit" engine/src/main/java | tar -x -C "$out/source"
find "$out/source" -name '*.java' > "$out/files.txt"
javac -d "$out/classes" "@$out/files.txt" \
    experiments/tree/src/main/java/rowcast/experiment/tree/MeasureTree.java
java -cp "$out/classes" rowcast.experiment.tree.MeasureTree
