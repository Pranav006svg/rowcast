// Puts mistakes into copies of the engine, one at a time, and shows which tests notice. A mistake
// that no test catches makes this fail. The quick tests run first. Tests tagged as slow run only if
// they notice nothing.
import { execFile } from "node:child_process";
import { cpSync, mkdirSync, readdirSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { availableParallelism } from "node:os";
import { delimiter, join } from "node:path";
import { promisify } from "node:util";

const run = promisify(execFile);
const compiledTests = join("engine", "build", "classes", "java", "test");

/** The file with the wrong code in it, or null if the right code is not there exactly once. */
function replaced(folder, file, before, after) {
  const text = readFileSync(join(folder, file), "utf8").replaceAll("\r\n", "\n");
  return text.split(before).length === 2 ? text.replace(before, () => after) : null;
}

/**
 * A mistake is [name, file, code, wrong code]. File, code and wrong code can repeat, for a mistake in
 * several places at once. With several test classes, each line says which of them noticed.
 */
export async function tryMistakes({ out, testClasses, libraries, mistakes }) {
  // All at once and first, because the tests take much longer.
  const outdated = mistakes.flatMap(([name, ...change]) =>
    change.flatMap((_, i) => (i % 3 === 0 && !replaced("engine/src/main/java", ...change.slice(i, i + 3)) ? [name] : [])));
  if (outdated.length) throw new Error(`the code to change was not found exactly once: ${outdated.join("; ")}`);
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
      writeFileSync(join(source, change[i]), replaced(source, ...change.slice(i, i + 3)));
    }
    const classes = join(folder, "classes");
    await run("javac", ["-d", classes, ...sources(source)]);
    const path = [classes, compiledTests, libraries].join(delimiter);
    let quick = await test(path, "--exclude-tag");
    // Broken code can run forever or stop everything. Then the first test class alone has to notice it.
    if ((quick.killed || Number.isNaN(quick.failed)) && testClasses.length > 1) {
      quick = { ...(await test(path, "--exclude-tag", testClasses.slice(0, 1))), endless: true };
    }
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
  async function test(path, tagOption, classes = testClasses) {
    // Broken code can run in circles or fill the memory, so time and memory are limited.
    const result = await run(
      "java",
      ["-Xmx1g", "--enable-native-access=ALL-UNNAMED", "-cp", path, "org.junit.platform.console.ConsoleLauncher", "execute",
        ...classes.flatMap((name) => ["--select-class", name]), tagOption, "slow",
        "--details=summary", "--disable-banner", "--disable-ansi-colors",
        "--config", "junit.jupiter.execution.timeout.default=60s",
        "--config", "junit.jupiter.execution.timeout.thread.mode.default=SEPARATE_THREAD"],
      { timeout: 100_000, maxBuffer: 1 << 26 },
    ).catch((error) => error);
    const text = String(result.stdout ?? "");
    const count = (what) => Number(text.match(new RegExp(`(\\d+) tests ${what}`))?.[1] ?? NaN);
    // For each failed test, its name and the first line of the reason.
    const names = testClasses.map((name) => name.split(".").pop());
    const reasons = [...text.matchAll(new RegExp(`(${names.join("|")}):(\\w+).*[\\s\\S]*?=> (.*)`, "g"))]
      .map(([, name, test, reason]) => {
        const where = names.length > 1 ? `${name}.${test}` : test;
        return `${where}: ${reason.trim().replace(/^[\w.]+(Error|Exception): /, "")}`;
      });
    return { passed: count("successful"), failed: count("failed"), reasons, end: result.code ?? 0, killed: result.killed };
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
  for (const [number, { name, passed, failed, reasons, end, endless }] of results.entries()) {
    const stopped = Number.isNaN(failed);
    const good = number === 0 ? failed === 0 && passed > 0 : failed > 0 || (stopped && end !== 0);
    if (!good) missed++;
    const how = stopped ? "the test run broke down" : `${failed} of ${failed + passed} tests failed`
      + (endless ? " (all test classes together did not come to an end)" : "");
    const noticed = new Set(reasons.map((reason) => reason.split(".")[0]));
    const by = testClasses.length > 1 && number > 0 && good ? `, noticed by ${[...noticed].join(" and ")}` : "";
    console.log(`${good ? "ok    " : "MISSED"} ${name}: ${how}${by}`);
    for (const reason of new Set(reasons.slice(0, 3))) console.log(`         ${reason.slice(0, 150)}`);
  }
  console.log(`${mistakes.length} mistakes, ${missed} problems`);
  process.exitCode = missed ? 1 : 0;
}
