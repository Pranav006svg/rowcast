// Runs every example in the WebAssembly build and fails if an answer differs in a single character
// from the recording, which the JVM made. So what a visitor sees live is what the tests have seen.
import { readFileSync } from "node:fs";
import vm from "node:vm";

const read = (path) => readFileSync(new URL(`../site/public/${path}`, import.meta.url));

vm.runInThisContext(read("engine/engine.wasm-runtime.js").toString());
const { exports: engine } = await TeaVM.wasmGC.load(read("engine/engine.wasm"));

let wrong = 0;
for (const { id, sql, method } of JSON.parse(read("runs/index.json"))) {
  const before = performance.now();
  engine.open(null);
  const opened = performance.now();
  const answer = engine.run(sql, method);
  const ran = performance.now();
  const same = `${answer}\n` === read(`runs/${id}.json`).toString();
  if (!same) wrong++;
  const ms = (from, to) => `${(to - from).toFixed(0)} ms`;
  console.log(`${same ? "same   " : "DIFFERS"} ${id}: opened in ${ms(before, opened)}, ran in ${ms(opened, ran)}`);
}

// The same library on both sides, and nothing is lost when it is handed out and opened again.
engine.open(null);
engine.run("UPDATE members SET name = 'Zoë 🚀' WHERE id = 788", null);
const pages = engine.pages();
engine.open(pages);
const { rows } = JSON.parse(engine.run("SELECT name FROM members WHERE id = 788", null));
if (rows[0][0] !== "'Zoë 🚀'" || Buffer.compare(Buffer.from(engine.pages()), Buffer.from(pages))) {
  console.log(`DIFFERS after opening the pages again: ${rows}`);
  wrong++;
}
process.exit(wrong ? 1 : 0);
