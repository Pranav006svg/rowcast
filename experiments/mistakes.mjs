// Puts mistakes into copies of the engine, one at a time, and shows which tests notice. A mistake
// that no test catches makes this fail. The quick tests run first. Tests tagged as slow run only if
// they notice nothing.
import { execFile } from "node:child_process";
import { cpSync, mkdirSync, readdirSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { availableParallelism } from "node:os";
import { delimiter, join } from "node:path";
import { promisify } from "node:util";

const run = promisify(execFile);
const testClasses = join("engine", "build", "classes", "java", "test");

/**
 * A mistake is [name, file, code, wrong code]. File, code and wrong code can repeat, for a mistake in
 * several places at once.
 */
export async function tryMistakes({ out, testClass, libraries, mistakes }) {
  rmSync(out, { recursive: true, force: true });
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
    for (let i = 0; i < (change?.length ?? 0); i += 3) {
      const [file, before, after] = change.slice(i, i + 3);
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

  /** Runs the tests with or without the ones tagged as slow. */
  async function test(path, tagOption) {
    // Broken code can run in circles or fill the memory, so time and memory are limited.
    const result = await run(
      "java",
      ["-Xmx1g", "-cp", path, "org.junit.platform.console.ConsoleLauncher", "execute",
        "--select-class", testClass, tagOption, "slow",
        "--details=summary", "--disable-banner", "--disable-ansi-colors",
        "--config", "junit.jupiter.execution.timeout.default=120s",
        "--config", "junit.jupiter.execution.timeout.thread.mode.default=SEPARATE_THREAD"],
      { timeout: 240_000, maxBuffer: 1 << 26 },
    ).catch((error) => error);
    const text = String(result.stdout ?? "");
    const count = (what) => Number(text.match(new RegExp(`(\\d+) tests ${what}`))?.[1] ?? NaN);
    // For each failed test, its name and the first line of the reason.
    const reasons = [...text.matchAll(new RegExp(`${testClass.split(".").pop()}:(\\w+).*[\\s\\S]*?=> (.*)`, "g"))]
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
}
