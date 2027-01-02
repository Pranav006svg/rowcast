import assert from 'node:assert/strict'
import { test } from 'node:test'
import { firstShown, labelBox, layout, MOST_CHILDREN, pathOf, plateWidth, SIGN, type Box, type MapLayout } from '../../lib/layout.ts'
import { leaves, parents, type Kind, type PlanStep } from '../../lib/run.ts'
import { title } from '../../lib/words.ts'
import { makePlan, runs } from './plans.ts'

const TAILS: Record<string, Kind[]> = {
  nothing: [],
  'columns only': ['COLUMNS'],
  'everything but groups': ['FILTER', 'SORT', 'COLUMNS', 'LIMIT'],
  'GROUP BY': ['GROUP', 'COLUMNS'],
  'GROUP BY with all the rest': ['FILTER', 'GROUP', 'HAVING', 'SORT', 'COLUMNS', 'LIMIT'],
}

const overlap = (a: Box, b: Box) =>
  a.x < b.x + b.width && b.x < a.x + a.width && a.y < b.y + b.height && b.y < a.y + a.height

function check(plan: PlanStep[], map: MapLayout) {
  const above = parents(plan)
  assert.equal(map.stations.length, plan.length, 'a station for every step')
  assert.deepEqual(new Set(map.stations.map((station) => station.step)).size, plan.length)
  assert.equal(map.lines.length, plan.length > 1 ? leaves(plan).length : 0, 'a line for every table, if there is a way to go')
  assert.equal(map.tracks.length, plan.length - 1, 'a way out of every step but the top')

  const at = (step: number) => map.stations.find((station) => station.step === step)?.at
  for (const track of map.tracks) {
    assert.deepEqual(track.points[0], at(track.step), 'it starts at its step')
    assert.deepEqual(track.points.at(-1), at(above[track.step] ?? -1), 'it ends at the step above')
    const below = (step: number): number[] => (plan[step]?.below.length ? plan[step].below.flatMap(below) : [step])
    assert.deepEqual([...track.lines].sort(), below(track.step).sort(), 'it carries every table below it')
  }

  // Nothing may cover anything else: the texts with room for a forecast, the stations, the names.
  const things: [string, Box][] = []
  for (const station of map.stations) {
    const step = plan[station.step] as PlanStep
    things.push([`text of ${title(step)}`, labelBox(station, title(step), 'kept 298 of 400')])
    const [w, h] = station.long === 'x' ? [station.length, 20] : [20, station.length]
    things.push([`station ${title(step)}`, { x: station.at.x - w / 2, y: station.at.y - h / 2, width: w, height: h }])
  }
  for (const line of map.lines) {
    const width = plateWidth(line.name)
    things.push([`name ${line.name}`, { x: line.plate.x - width / 2, y: line.plate.y - 12, width, height: 24 }])
  }
  for (const child of map.fan?.children ?? []) things.push(['tree child', { x: child.x - 20, y: child.y - 10, width: 40, height: 20 }])
  const signs = map.stations.map((station): [string, Box] => [`sign at ${station.step}`, {
    x: station.sign.x - SIGN.width / 2, y: station.sign.y - SIGN.height / 2, width: SIGN.width, height: SIGN.height,
  }])
  const fixed = things.length
  things.push(...signs)
  things.forEach(([name, box], i) => {
    const inside = box.x >= 0 && box.y >= 0 && box.x + box.width <= map.width && box.y + box.height <= map.height
    assert.ok(inside, `${name} leaves the map: ${JSON.stringify(box)} in ${map.width} x ${map.height}`)
    if (i >= fixed) return // There is only one sign at a time.
    for (const [other, otherBox] of things.slice(i + 1)) {
      assert.ok(!overlap(box, otherBox), `${name} covers ${other}: ${JSON.stringify(box)} ${JSON.stringify(otherBox)}`)
    }
  })
}

for (const wide of [true, false]) {
  const screen = wide ? 'wide' : 'phone'
  for (const tables of [1, 2, 3, 4, 5, 6, 8]) {
    for (const [name, tail] of Object.entries(TAILS)) {
      test(`${screen}: ${tables} tables, ${name}`, () => {
        for (const lookup of [null, ...Array(tables).keys()]) {
          const plan = makePlan(tables, tail, lookup)
          check(plan, layout(plan, 'x', lookup === null ? 0 : 6, wide))
          const long = plan.map((step) => ({ ...step, table: step.table && `a_very_long_name_of_${step.table}` }))
          check(long, layout(long, 'x', lookup === null ? 0 : 6, wide))
        }
      })
    }
  }
  test(`${screen}: every recorded run`, () => {
    for (const run of runs) check(run.plan, layout(run.plan, run.sql, 6, wide))
  })
}

test('a phone map is as wide as a phone', () => {
  for (const tables of [1, 6]) assert.equal(layout(makePlan(tables, ['COLUMNS']), 'x', 0, false).width, 360)
})

test('the tree is on the map only if one step searches an index', () => {
  assert.ok(layout(makePlan(3, ['COLUMNS'], 1), 'x', 6, true).fan)
  const two = makePlan(3, ['COLUMNS'], 1).map((step) => (step.step === 0 ? { ...step, kind: 'INDEX' as const } : step))
  assert.equal(layout(two, 'x', 6, true).fan, null)
})

test('a table that is read twice gets its words from the SQL as names', () => {
  const sql = 'SELECT 1 FROM staff a JOIN staff b ON TRUE'
  const plan = makePlan(2, ['COLUMNS']).map((step) => ({ ...step, table: step.table && 'staff' }))
  const a = sql.indexOf('staff a'), b = sql.indexOf('staff b')
  const [first, second] = plan
  if (!first || !second) throw new Error()
  first.parts = [{ start: a, end: a + 7 }]
  second.parts = [{ start: b, end: b + 7 }]
  assert.deepEqual(layout(plan, sql, 0, true).lines.map((line) => line.name), ['staff a', 'staff b'])
})

test('of many children, the visited one is always shown', () => {
  for (let visited = 0; visited < 40; visited++) {
    const first = firstShown(40, visited)
    assert.ok(first >= 0 && first <= visited && visited < first + MOST_CHILDREN && first + MOST_CHILDREN <= 40)
  }
  assert.equal(firstShown(3, 2), 0)
})

test('a path moved sideways stays parallel around a corner', () => {
  const corner = [{ x: 0, y: 0 }, { x: 100, y: 0 }, { x: 100, y: 100 }]
  assert.equal(pathOf(corner, 10, 0), 'M0 10L90 10Q90 10 90 10L90 100')
})
