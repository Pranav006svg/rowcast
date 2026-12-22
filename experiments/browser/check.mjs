// Fails if the WebAssembly build gives a different answer from the JVM.
import { readFileSync } from "node:fs";
import vm from "node:vm";

const read = (name) => readFileSync(new URL(`build/${name}`, import.meta.url));

vm.runInThisContext(read("site/engine.wasm-runtime.js").toString());
const { exports } = await TeaVM.wasmGC.load(read("site/engine.wasm"));

const want = read("jvm-report.txt").toString().trimEnd().split("\n");
const got = exports.report().trimEnd().split("\n");
let wrong = want.length === got.length ? 0 : 1;
want.forEach((line, i) => {
  if (line === got[i]) return;
  wrong++;
  console.error(`JVM:     ${line}\nbrowser: ${got[i]}`);
});
console.log(`${want.length} results compared, ${wrong} different`);
process.exit(wrong ? 1 : 0);
