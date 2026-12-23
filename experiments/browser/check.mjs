// Fails if the WebAssembly build gives a different answer from the JVM. Runs in Node, so CI needs
// no browser. browsers.mjs does the same in real ones.
import { readFileSync } from "node:fs";
import vm from "node:vm";
import { compare } from "./compare.mjs";

const read = (name) => readFileSync(new URL(`build/site/${name}`, import.meta.url));

vm.runInThisContext(read("engine.wasm-runtime.js").toString());
const { exports } = await TeaVM.wasmGC.load(read("engine.wasm"));
process.exit(compare("Node", exports.report()) ? 1 : 0);
