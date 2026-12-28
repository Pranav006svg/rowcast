// Breaks the B+ tree on purpose, one mistake at a time, in a copy of the engine, and shows which
// tests notice. A mistake that no test catches makes this fail. The quick tests run first. The slow
// one, a million operations, runs only if they notice nothing.
// Usage, from the project folder: ./gradlew :experiments:tree:breakTree
import { execFile } from "node:child_process";
import { cpSync, mkdirSync, readdirSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { availableParallelism } from "node:os";
import { delimiter, join } from "node:path";
import { promisify } from "node:util";

const run = promisify(execFile);
const tree = "rowcast/index/BPlusTree.java";
const cursor = "rowcast/index/Cursor.java";
const checker = "rowcast/index/TreeChecker.java";

const mistakes = [
  ["split: the new key is not given to the parent", tree,
    "put(path, depth - 1, path.get(depth - 1).child(), pointer);", ""],
  ["split: the new key goes one place too far left in the parent", tree,
    "path.get(depth - 1).child(), pointer);", "Math.max(0, path.get(depth - 1).child() - 1), pointer);"],
  ["split: one entry is lost at the cut", tree,
    "right.entries = entries.subList(cut, entries.size());",
    "right.entries = entries.subList(cut + 1, entries.size());"],
  ["split: the first child of the new inner node is wrong", tree,
    "right.link = Entry.child(middle);", "right.link = left.link;"],
  ["split: the root's old first child is forgotten", tree,
    "top.link = left.page;", "top.link = right.page;"],
  ["leaf link: a split does not link the left leaf to the new one", tree,
    "left.next = right.page;", "left.next = left.next;"],
  ["leaf link: a split drops the link to the leaves further right", tree,
    "right.next = full.next;", ""],
  ["leaf link: a merge keeps the link to the freed leaf", tree,
    "left.next = right.next;", ""],
  ["merge: nothing is ever merged or borrowed", tree,
    "if (!needsHelp) return;", "if (true) return;"],
  ["merge: the right node's entries are lost", tree,
    "together.addAll(right.entries);", ""],
  ["merge: the freed page is not given back", tree,
    "space.free(right.page);", ""],
  ["merge: the parent keeps its key for the freed page", tree,
    "merge(left, right, together);\n            removeSeparator(parent.page, between);",
    "merge(left, right, together);"],
  ["merge: the parent is not checked afterwards", tree,
    "        refill(path, depth - 1);\n", ""],
  ["merge: the key between two inner nodes is lost", tree,
    "if (left.level > 0) {", "if (false) {"],
  ["borrow: the parent keeps the old key", tree,
    "Entry.withChild(separator, right.page));\n        }",
    "Entry.withChild(parent.separator(between), right.page));\n        }"],
  ["root: an inner root with one child stays", tree,
    "shrink();\n            return;", "return;"],
  ["last leaf: every leaf may be nearly empty", tree,
    "depth == 0 || isLastLeaf(page) ? empty", "depth == 0 || page.level() == 0 ? empty"],
  ["last leaf: it stays when it is empty", tree,
    "depth == 0 || isLastLeaf(page) ? empty", "isLastLeaf(page) ? false : depth == 0 ? empty"],
  ["last leaf: it is refilled like any other", tree,
    "depth == 0 || isLastLeaf(page) ? empty", "depth == 0 ? empty"],
  ["last leaf: inner nodes on the right edge are treated like it", tree,
    "return page.level() == 0 && page.next() == 0;", "return page.next() == 0;"],
  ["end split: used in any leaf", tree,
    "highest = isLastLeaf(page) && at", "highest = page.level() == 0 && at"],
  ["end split: used for any new key in the last leaf", tree,
    "highest = isLastLeaf(page) && at == page.slotCount();", "highest = isLastLeaf(page);"],
  ["end split: never used", tree,
    "highest = isLastLeaf(page) && at == page.slotCount();", "highest = false;"],
  ["checker: every leaf may be nearly empty", checker,
    "level == 0 && high == null;", "level == 0;"],
  ["checker: the last leaf may be empty", checker,
    "isLastLeaf ? page.slotCount() == 0 :", "isLastLeaf ? false :"],
  ["scan: an open cursor does not notice changes", cursor,
    "treeChanges != tree.changes()", "treeChanges == -1"],
  ["scan: stops at the end of the first leaf", cursor,
    "if (nextLeaf == 0) return false;", "if (true) return false;"],
];

const out = "experiments/tree/build/broken";
rmSync(out, { recursive: true, force: true });

const libraries = process.argv[2];
const testClasses = join("engine", "build", "classes", "java", "test");

function sources(folder) {
  return readdirSync(folder, { recursive: true })
    .filter((name) => name.endsWith(".java"))
    .map((name) => join(folder, name));
}

async function attempt(name, change, number) {
  const folder = join(out, String(number));
  const source = join(folder, "source");
  mkdirSync(folder, { recursive: true });
  cpSync("engine/src/main/java", source, { recursive: true });
  if (change) {
    const [file, before, after] = change;
    const path = join(source, file);
    const text = readFileSync(path, "utf8").replaceAll("\r\n", "\n");
    if (text.split(before).length !== 2) throw new Error(`${name}: the code to change was not found once`);
    writeFileSync(path, text.replace(before, () => after));
  }
  const classes = join(folder, "classes");
  await run("javac", ["-d", classes, ...sources(source)]);
  const path = [classes, testClasses, libraries].join(delimiter);
  const quick = await test(path, "--exclude-tag");
  if (change && quick.end !== 0) return { name, ...quick };
  const slow = await test(path, "--include-tag");
  return {
    name,
    passed: quick.passed + slow.passed,
    failed: quick.failed + slow.failed,
    reasons: [...quick.reasons, ...slow.reasons],
    end: quick.end || slow.end,
  };
}

/** Runs the tree tests with or without the ones tagged as slow. */
async function test(path, tagOption) {
  // A broken tree can search in circles or fill the memory, so time and memory are limited.
  const result = await run(
    "java",
    ["-Xmx1g", "-cp", path, "org.junit.platform.console.ConsoleLauncher", "execute",
      "--select-class", "rowcast.index.BPlusTreeTest", tagOption, "slow",
      "--details=summary", "--disable-banner", "--disable-ansi-colors",
      "--config", "junit.jupiter.execution.timeout.default=120s",
      "--config", "junit.jupiter.execution.timeout.thread.mode.default=SEPARATE_THREAD"],
    { timeout: 240_000, maxBuffer: 1 << 26 },
  ).catch((error) => error);
  const text = String(result.stdout ?? "");
  const count = (what) => Number(text.match(new RegExp(`(\\d+) tests ${what}`))?.[1] ?? NaN);
  // For each failed test, its name and the first line of the reason.
  const reasons = [...text.matchAll(/BPlusTreeTest:(\w+).*[\s\S]*?=> (.*)/g)]
    .map(([, test, reason]) => `${test}: ${reason.trim().replace(/^[\w.]+(Error|Exception): /, "")}`);
  return { passed: count("successful"), failed: count("failed"), reasons, end: result.code ?? 0 };
}

const jobs = [["nothing changed", null], ...mistakes.map(([name, ...change]) => [name, change])];
const results = new Array(jobs.length);
let next = 0;
async function worker() {
  while (next < jobs.length) {
    const number = next++;
    results[number] = await attempt(...jobs[number], number);
  }
}
// Each run uses about one core and up to 1 GB, so leave some of the machine alone.
await Promise.all(Array.from({ length: Math.min(10, Math.ceil(availableParallelism() / 3)) }, worker));

let missed = 0;
for (const [number, { name, passed, failed, reasons, end }] of results.entries()) {
  const stopped = Number.isNaN(failed);
  const good = number === 0 ? failed === 0 && passed > 0 : failed > 0 || (stopped && end !== 0);
  if (!good) missed++;
  const how = stopped ? "the test run broke down" : `${failed} of ${failed + passed} tests failed`;
  console.log(`${good ? "ok    " : "MISSED"} ${name}: ${how}`);
  for (const reason of new Set(reasons.slice(0, 3))) console.log(`         ${reason.slice(0, 150)}`);
}
console.log(`${mistakes.length} mistakes, ${missed} problems`);
process.exitCode = missed ? 1 : 0;
