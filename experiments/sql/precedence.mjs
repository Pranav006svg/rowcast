// Asks SQLite whether Rowcast's parser groups operators as SQLite does. For each random condition
// without brackets, SQLite runs it as it is and with the brackets that Rowcast would put.
// Usage, from the project folder: ./gradlew :experiments:sql:precedenceCheck
import { readFileSync } from "node:fs";
import { DatabaseSync } from "node:sqlite";

const file = new URL("build/conditions.txt", import.meta.url);
const database = new DatabaseSync(":memory:");
const run = (condition) => database.prepare(`SELECT (${condition}) AS answer`).get().answer;

let different = 0;
let noticed = 0;
let changed = 0;
const lines = readFileSync(file, "utf8").trimEnd().split(/\r?\n/);
for (const line of lines) {
  const [plain, right, wrong] = line.split("\t");
  const answer = run(plain);
  if (answer !== run(right)) {
    different++;
    if (different <= 5) console.error(`${plain}\n  Rowcast reads it as ${right}`);
  }
  if (right !== wrong) changed++;
  if (answer !== run(wrong)) noticed++;
}
const version = database.prepare("SELECT sqlite_version() AS v").get().v;
console.log(`SQLite ${version}: ${lines.length} conditions compared, ${different} different`);
console.log(`With AND and OR swapped, ${changed} are grouped differently and ${noticed} give another answer`);
process.exitCode = different === 0 && noticed > 0 ? 0 : 1;
