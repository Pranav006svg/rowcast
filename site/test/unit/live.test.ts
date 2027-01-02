// The engine that visitors get, on statements that nobody prepared. Whatever it answers, the page
// must be able to draw every moment of it.
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { test } from 'node:test'
import vm from 'node:vm'
import { nextMove, repeats, stretches } from '../../lib/forward.ts'
import { layout } from '../../lib/layout.ts'
import { decode, pageOwner, type Method, type Problem, type Run, type RunFile } from '../../lib/run.ts'
import { marks } from '../../lib/sql.ts'
import { stateAt } from '../../lib/state.ts'
import { stopsFor, type Detail } from '../../lib/stops.ts'
import { countOf, sentence, story, waiting } from '../../lib/words.ts'
import { run as recorded } from './plans.ts'

const read = (name: string) => readFileSync(new URL(`../../public/engine/${name}`, import.meta.url))
vm.runInThisContext(read('engine.wasm-runtime.js').toString())
interface Exports { open(pages: Int8Array | null): void; run(sql: string, method: Method | null): string; pages(): Int8Array }
const { exports: engine } = await (globalThis as unknown as { TeaVM: { wasmGC: { load(wasm: Buffer): Promise<{ exports: Exports }> } } }).TeaVM.wasmGC.load(read('engine.wasm'))

function answers(...statements: string[]): (Run | Problem)[] {
  engine.open(null)
  return statements.map((sql) => {
    const answer = JSON.parse(engine.run(sql, null)) as RunFile | Problem
    return 'events' in answer ? decode(answer) : answer
  })
}
const ran = (...statements: string[]) => answers(...statements).at(-1) as Run
const BAD = /undefined|NaN|\[object|null/

/** Every number in it can be drawn. */
function finite(value: unknown) {
  if (typeof value === 'number') assert.ok(Number.isFinite(value))
  else if (value && typeof value === 'object') Object.values(value).forEach(finite)
}

const STATEMENTS = [
  'SELECT * FROM members',
  'SELECT name, name, 1, 1, NULL FROM cities;',
  'SELECT COUNT(*) FROM loans',
  "SELECT * FROM members WHERE name = 'nobody'",
  'SELECT a.name, b.name, c.name FROM cities a JOIN cities b ON a.id <> b.id LEFT JOIN cities c ON c.id = b.id + 1 ORDER BY a.name DESC',
  'SELECT city, COUNT(*) FROM branches GROUP BY city HAVING COUNT(*) > 1 LIMIT 0',
  'DELETE FROM cities',
  'DELETE FROM loans WHERE returned IS NULL',
  'UPDATE members SET id = id + 1',
  "UPDATE books SET title = '<img src=x onerror=alert(1)>' WHERE code = 'B01'",
  "INSERT INTO cities VALUES (4, 'Pune'), (5, 'Goa')",
  'CREATE TABLE pets (id INT PRIMARY KEY, name TEXT)',
  'CREATE INDEX members_by_name ON members (name)',
  "SELECT '" + 'x'.repeat(4_000) + "' FROM members",
  'SELECT ' + Array.from({ length: 1_500 }, () => '1').join(',') + ' FROM cities',
]

for (const sql of STATEMENTS) {
  test(`every moment can be drawn: ${sql.slice(0, 60)}`, () => {
    const run = ran(sql)
    assert.ok(run.outcome === 'rows' || run.outcome === 'changed', JSON.stringify(run).slice(0, 300))
    for (const event of run.events) assert.doesNotMatch(sentence(run, event).replaceAll('NULL', ''), BAD)
    for (const detail of ['event', 'move', 'row'] as Detail[]) {
      const stops = stopsFor(run, detail)
      assert.equal(stops.at(-1), run.events.length - 1)
      const each = Math.ceil(stops.length / 150) // Some of them are enough.
      stops.forEach((end, i) => {
        if (i % each && i < stops.length - 3) return
        const from = (stops[i - 1] ?? -1) + 1
        const state = stateAt(run, end, from)
        assert.match(story(run, from, end), /./)
        assert.doesNotMatch(story(run, from, end), BAD)
        assert.doesNotMatch(waiting(run, state), BAD)
        for (const step of run.plan) assert.doesNotMatch(countOf(run, state, step), BAD)
        for (const { page } of state.pool) if (page !== null) pageOwner(run, page, state.taken)
      })
    }
    for (const wide of [true, false]) {
      if (run.plan.length) finite(layout(run.plan, run.sql, 0, wide))
    }
    assert.equal(marks(run, [0]).map((piece) => piece.text).join(''), run.sql)
  })
}

test('a change shows its new pages, and every page that it wrote', () => {
  const run = ran("UPDATE members SET name = 'A'")
  const end = stateAt(run, run.events.length - 1)
  assert.ok(end.taken.size > 10)
  assert.equal(run.outcome, 'changed')
  const insert = ran('CREATE TABLE pets (name TEXT)', "INSERT INTO pets VALUES ('Rex'), ('Mia')")
  const stops = stopsFor(insert, 'row')
  const said = stops.map((end, i) => story(insert, (stops[i - 1] ?? -1) + 1, end))
  assert.equal(said.filter((each) => each.startsWith('A row was written to page')).length, 2)
  assert.match(said[0] ?? '', /^The parser read the SQL/)
  assert.match(said.at(-1) ?? '', /^The change is done. 1 page that was changed in memory went back/)
  const after = stateAt(insert, insert.events.length - 1)
  assert.equal(after.writes, insert.events.filter((event) => event.event === 'PageWrite').length)
})

test('the map keeps the index as it was when rows were looked for', () => {
  const run = ran("UPDATE members SET name = 'A' WHERE id = 788")
  const searched = stateAt(run, run.events.length - 1).search
  assert.equal(searched?.pages.length, 2)
  for (const page of searched?.pages ?? []) assert.ok(run.nodes.some((node) => node.page === page))
})

test('a mistake has a place, also at the end of the text', () => {
  for (const [sql, wrong] of [['SELECT nme FROM members', 'nme'], ['SELECT name FROM', ''], ['SELECT 1; SELECT 2', ';'], ["SELECT 'a FROM members", "'"], ['', '']]) {
    const [problem] = answers(sql ?? '') as Problem[]
    assert.equal(problem?.outcome, 'error', sql)
    assert.equal(sql?.slice(problem?.start, problem?.end), wrong, problem?.message)
    assert.equal(problem?.tables.length, 6)
  }
})

test('a statement that is stopped can still be watched', () => {
  const run = ran('SELECT a.id FROM members a JOIN members b ON a.id <> b.id')
  assert.equal(run.outcome, 'stopped')
  assert.match(run.message ?? '', /50,000 rows/)
  assert.equal(run.events.length, 12_000)
  assert.ok(run.total > 12_000)
})

test('fast-forward finds the members in Out in Chennai, and shows the first and last ones', () => {
  const run = recorded('out-in-chennai')
  const stops = stopsFor(run, 'row')
  const fast = stretches(repeats(run), stops, 10)
  assert.deepEqual(fast.map((each) => [each.repeat.rows, each.repeat.what]), [[1200, 'rows of members'], [80, 'rows of books']])
  const members = fast[0]
  assert.ok(members)
  let time = 0
  let moves = 0
  for (let at = 0; at < stops.length - 1; moves++) {
    const move = nextMove(fast, at, 10)
    assert.ok(move.to > at, 'it always goes on')
    if (at < members.first || at >= members.last) assert.ok(move.to === at + 1 || move.stretch !== members)
    at = move.to
    time += move.wait
  }
  assert.ok(time < 60_000 && moves < stops.length / 2, `${time} ms in ${moves} moves`)
})

test('fast-forward leaves short and mixed stretches alone', () => {
  assert.deepEqual(stretches(repeats(recorded('one-member')), [0, 1, 2], 10), [])
  const science = recorded('science-books-out')
  for (const each of repeats(science)) {
    const rows = stopsFor(science, 'row').filter((end) => end >= each.from && end <= each.to).length
    assert.equal(rows, each.rows)
  }
  // In small stops a row takes several of them, and the stretch is the same rows.
  for (const detail of ['move', 'event'] as Detail[]) {
    const run = recorded('out-in-chennai')
    const stops = stopsFor(run, detail)
    const [first] = stretches(repeats(run), stops, 10)
    assert.equal(first?.repeat.rows, 1200)
    assert.ok((stops[first?.first ?? 0] ?? 0) > (first?.repeat.from ?? 0) && (stops[first?.last ?? 0] ?? 0) <= (first?.repeat.to ?? 0))
  }
})
