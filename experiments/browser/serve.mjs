// Serves the built page and engine on this computer only, for tests in real browsers.
import { createServer } from "node:http";
import { readFile } from "node:fs/promises";

export const site = new URL("build/site/", import.meta.url);
const served = new Set(["index.html", "engine.wasm", "engine.wasm-runtime.js", "engine.js"]);
const types = { html: "text/html", js: "text/javascript", wasm: "application/wasm" };

export async function serve() {
  const server = createServer(async (request, response) => {
    const name = request.url === "/" ? "index.html" : request.url.slice(1);
    if (!served.has(name)) return response.writeHead(404).end();
    const body = await readFile(new URL(name, site));
    response.writeHead(200, { "content-type": types[name.split(".").pop()] }).end(body);
  }).listen(0, "127.0.0.1");
  await new Promise((ready) => server.once("listening", ready));
  return { address: `http://127.0.0.1:${server.address().port}/`, close: () => server.close() };
}
