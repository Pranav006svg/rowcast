// Times both browser builds in three browsers. Close other programs first.
import { readFile } from "node:fs/promises";
import { brotliCompressSync, gzipSync } from "node:zlib";
import { chromium, firefox, webkit } from "playwright";
import { serve, site } from "./serve.mjs";

for (const file of ["engine.wasm", "engine.wasm-runtime.js", "engine.js"]) {
  const bytes = await readFile(new URL(file, site));
  console.log(`${file}: ${bytes.length} bytes, gzip ${gzipSync(bytes).length}, brotli ${brotliCompressSync(bytes).length}`);
}

const { address, close } = await serve();

for (const [name, type] of Object.entries({ chromium, firefox, webkit })) {
  const browser = await type.launch();
  const page = await browser.newPage();
  for (const kind of ["wasm", "js"]) {
    await page.goto(address);
    const result = await page.evaluate((k) => window.bench(k), kind);
    console.log(`\n${name} ${browser.version()} ${kind}, loaded in ${result.loadMs.toFixed(1)} ms`);
    for (const r of result.rows) {
      console.log(`${r.name.padEnd(8)} first ${r.first.toFixed(1).padStart(6)} ms  median ${r.median.toFixed(1).padStart(6)} ms  checksum ${r.sum}`);
    }
  }
  await browser.close();
}
close();
