import assert from 'node:assert/strict'
import { test } from 'node:test'
import { parents, type Run } from '../../lib/run.ts'
import { marks } from '../../lib/sql.ts'
import { stateAt } from '../../lib/state.ts'
import { stopOf, stopsFor, usualDetail, type Detail } from '../../lib/stops.ts'
import { countOf, sentence, story, waiting } from '../../lib/words.ts'
import { run, runs } from './plans.ts'

const words = (each: Run, step: number) => each.plan[step]?.parts.map((part) => each.sql.slice(part.start, part.end))

for (const each of runs) {
  test(`${each.id}: what the site shows at the end is what the engine gave`, () => {
    const state = stateAt(each, each.events.length - 1)
    if (each.events.length === each.total) assert.deepEqual(state.result, each.rows)
    else assert.ok(each.events.length < each.total)
    const count = (kind: string) => each.events.filter((event) => event.event === kind).length
    assert.equal(state.hits, count('PoolHit'))
    assert.equal(state.reads, count('PageRead'))
    assert.equal(state.given.reduce((a, b) => a + b, 0), count('RowGiven'))
  })

  test(`${each.id}: every event is in exactly one stop`, () => {
    for (const detail of ['event', 'move', 'row'] as Detail[]) {
      const stops = stopsFor(each, detail)
      assert.equal(stops.at(-1), each.events.length - 1)
      stops.forEach((end, i) => assert.ok(i === 0 || end > (stops[i - 1] ?? 0), 'they go forward'))
      for (const i of [0, 7, each.events.length - 1]) {
        const stop = stopOf(stops, i)
        assert.ok(i <= (stops[stop] ?? -1) && i > (stops[stop - 1] ?? -1))
      }
      // Rows and pages counted stop by stop add up to the whole run.
      if (detail !== 'row') continue
      let reads = 0
      stops.forEach((end, i) => { reads += stateAt(each, end, (stops[i - 1] ?? -1) + 1).stopReads })
      assert.equal(reads, stateAt(each, each.events.length - 1).reads)
    }
  })

  test(`${each.id}: every stop can be put into words`, () => {
    for (const event of each.events) assert.doesNotMatch(sentence(each, event), /undefined|null|NaN/)
    const stops = stopsFor(each, 'row')
    stops.forEach((end, i) => assert.doesNotMatch(story(each, (stops[i - 1] ?? -1) + 1, end), /undefined|null|NaN|^$/))
    const state = stateAt(each, each.events.length - 1)
    for (const step of each.plan) assert.doesNotMatch(countOf(each, state, step), /undefined|NaN/)
    assert.doesNotMatch(waiting(each, state), /undefined|NaN/)
  })

  test(`${each.id}: the marked SQL is still the same SQL`, () => {
    for (const step of each.plan) {
      const pieces = marks(each, [step.step])
      assert.equal(pieces.map((piece) => piece.text).join(''), each.sql)
      const marked = pieces.filter((piece) => piece.active).map((piece) => piece.text).join('')
      assert.equal(marked, words(each, step.step)?.join(''))
    }
  })

  test(`${each.id}: every step has its part of the SQL from the engine`, () => {
    assert.ok(each.plan.every((step) => step.parts.length > 0))
    assert.equal(parents(each.plan).filter((above) => above === null).length, 1)
  })
}

test('the steps point at the right words', () => {
  const each = run('science-books-out')
  assert.deepEqual(each.plan.map((step) => words(each, step.step)), [
    ['loans l'],
    ['members m', 'm.id = l.member'],
    ['JOIN members m ON m.id = l.member'],
    ['books b'],
    ['JOIN books b ON b.code = l.book'],
    ['l.returned IS NULL', "b.topic = 'Science'"],
    ['l.due'],
    ['m.name', 'b.title', 'l.due'],
    ['LIMIT 8'],
  ])
})

test('columns know their table', () => {
  const pieces = marks(run('science-books-out'), [])
  assert.equal(pieces.find((piece) => piece.text === 'm.name')?.table, 1)
  assert.equal(pieces.find((piece) => piece.text === 'loans l')?.table, 0)
  assert.ok(pieces.find((piece) => piece.text === 'JOIN')?.keyword)
})

test('large runs are grouped and small ones are not', () => {
  assert.equal(usualDetail(run('one-member')), 'event')
  assert.equal(usualDetail(run('science-books-out')), 'row')
  const stops = stopsFor(run('science-books-out'), 'row').length
  assert.ok(stops > 480 && stops < 520, `400 loans and 80 books in ${stops} stops`)
})

test('a run that was cut says so', () => {
  const cut = run('never-borrowed')
  assert.ok(cut.total > cut.events.length)
  assert.equal(runs.filter((each) => each.total > each.events.length).length, 1)
})

test('the engine has no forecast yet, so no run has one', () => {
  for (const each of runs) for (const step of each.plan) assert.equal(step.forecast, undefined)
})

test('a search goes from the root to a leaf', () => {
  const each = run('science-books-out')
  const first = each.events.findIndex((event) => event.event === 'TreeVisit' && event.level === 0)
  const search = stateAt(each, first).search
  assert.equal(search?.pages.length, 2)
  assert.equal(search?.pages[0], each.plan[1]?.tree)
})

test('a dropped row stands at the filter, with the reason', () => {
  const each = run('science-books-out')
  const stops = stopsFor(each, 'row')
  const from = (stops[83] ?? 0) + 1, to = stops[84] ?? 0
  assert.equal(story(each, from, to), 'From loans: id 2, member 275, book B80. It was joined with members and books. Dropped, because l.returned IS NULL is false.')
  const state = stateAt(each, to, from)
  assert.equal(each.plan[state.active ?? -1]?.kind, 'FILTER')
  assert.equal(state.row?.step, 0)
  assert.deepEqual(state.row?.values.slice(0, 3), ['2', '275', "'B80'"])
})

test('a step always has a higher number than the steps below it', () => {
  for (const each of runs) for (const step of each.plan) assert.ok(step.below.every((below) => below < step.step))
})

test('an index on the map holds a key for every row of its table', () => {
  const members = run('out-in-chennai').plan.find((step) => step.kind === 'SCAN' && step.table === 'members')
  const rows = stateAt(run('out-in-chennai'), run('out-in-chennai').events.length - 1).given[members?.step ?? -1]
  for (const id of ['science-books-out', 'one-member', 'who-borrowed-cosmos']) {
    const { nodes } = run(id)
    for (const node of nodes) for (const child of node.children) assert.ok(nodes.some((other) => other.page === child))
    const root = nodes.find((node) => node.page === 3)
    const keys = nodes.filter((node) => node.tree === 3 && node.level === 0).flatMap((node) => node.keys.map(Number))
    assert.equal(keys.length, rows)
    assert.deepEqual(keys.toSorted((a, b) => a - b), Array.from(keys, (_, i) => i + 1))
    // Every search in the recording went to the leaf that really has the key.
    assert.equal(root?.children.length, (root?.keys.length ?? 0) + 1)
  }
})
