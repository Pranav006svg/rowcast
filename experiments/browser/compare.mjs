// Compares a report from the WebAssembly build with the JVM's. Returns the number of differences.
import { readFileSync } from "node:fs";

export function compare(where, report) {
  const file = new URL("build/jvm-report.txt", import.meta.url);
  const want = readFileSync(file).toString().trimEnd().split("\n");
  const got = report.trimEnd().split("\n");
  let wrong = want.length === got.length ? 0 : 1;
  want.forEach((line, i) => {
    if (line === got[i]) return;
    wrong++;
    console.error(`JVM: ${line}\n${where}: ${got[i]}`);
  });
  console.log(`${where}: ${want.length} results compared, ${wrong} different`);
  return wrong;
}
