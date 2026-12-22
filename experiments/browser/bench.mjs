// Times both browser builds in three browsers. Close other programs first.
import { createServer } from "node:http";
import { readFile } from "node:fs/promises";
import { brotliCompressSync, gzipSync } from "node:zlib";
import { chromium, firefox, webkit } from "playwright";

const site = new URL("build/site/", import.meta.url);
const served = new Set(["index.html", "engine.wasm", "engine.wasm-runtime.js", "engine.js"]);
const types = { html: "text/html", js: "text/javascript", wasm: "application/wasm" };

for (const file of ["engine.wasm", "engine.wasm-runtime.js", "engine.js"]) {
  const bytes = await readFile(new URL(file, site));
  console.log(`${file}: ${bytes.length} bytes, gzip ${gzipSync(bytes).length}, brotli ${brotliCompressSync(bytes).length}`);
}

const server = createServer(async (request, response) => {
  const name = request.url === "/" ? "index.html" : request.url.slice(1);
  if (!served.has(name)) return response.writeHead(404).end();
  const body = await readFile(new URL(name, site));
  response.writeHead(200, { "content-type": types[name.split(".").pop()] }).end(body);
}).listen(0, "127.0.0.1");
await new Promise((ready) => server.once("listening", ready));

for (const [name, type] of Object.entries({ chromium, firefox, webkit })) {
  const browser = await type.launch();
  const page = await browser.newPage();
  for (const kind of ["wasm", "js"]) {
    await page.goto(`http://127.0.0.1:${server.address().port}/`);
    const result = await page.evaluate((k) => window.bench(k), kind);
    console.log(`\n${name} ${browser.version()} ${kind}, loaded in ${result.loadMs.toFixed(1)} ms`);
    for (const r of result.rows) {
      console.log(`${r.name.padEnd(8)} first ${r.first.toFixed(1).padStart(6)} ms  median ${r.median.toFixed(1).padStart(6)} ms  checksum ${r.sum}`);
    }
  }
  await browser.close();
}
server.close();
