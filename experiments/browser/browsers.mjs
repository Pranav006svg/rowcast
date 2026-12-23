// Fails if the WebAssembly build gives a different answer from the JVM in a real browser.
// Run the Gradle task browserCheck first: it builds the page and the JVM's report.
// Usage: node browsers.mjs [chromium] [firefox] [webkit]. All three if none is named.
import * as playwright from "playwright";
import { compare } from "./compare.mjs";
import { serve } from "./serve.mjs";

const names = process.argv.length > 2 ? process.argv.slice(2) : ["chromium", "firefox", "webkit"];
const { address, close } = await serve();

async function check(name) {
  const browser = await playwright[name].launch();
  try {
    const page = await browser.newPage();
    await page.goto(address);
    const report = await page.evaluate(async () => {
      const { exports } = await TeaVM.wasmGC.load("engine.wasm");
      return exports.report();
    });
    return compare(`${name} ${browser.version()}`, report);
  } finally {
    await browser.close();
  }
}

const results = await Promise.allSettled(names.map(check));
close();
for (const { reason } of results) if (reason) console.error(reason.message);
process.exitCode = results.every((r) => r.value === 0) ? 0 : 1;
