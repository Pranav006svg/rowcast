// Fast-forward. A hash join that stores 1,200 members does the same thing 1,200 times, and nobody
// wants to watch that for two minutes. So Play shows the first few rows at the usual speed, runs
// through the others, and slows down for the last ones. Nothing is skipped: every row is counted,
// and the page says what is going on.

import { leaves, type Run } from './run.ts'
import { stopOf, stopsFor } from './stops.ts'

/** Neighbouring rows that all went the same way, from the first event to the last. */
export interface Repeat { from: number; to: number; rows: number; what: string }

/** Where Play runs: from this stop to that one. */
export interface Stretch { first: number; last: number; repeat: Repeat }

/** Rows at the usual speed before and after. */
const BEFORE = 4
const AFTER = 2
/** A stretch that takes this long at the usual speed is left alone. */
const PATIENCE = 3
const SECONDS = 2
const PICTURES = 30 // In a second.

export function repeats(run: Run): Repeat[] {
  const stops = stopsFor(run, 'row')
  const tables = new Map(leaves(run.plan).map((leaf) => [leaf.step, leaf.table]))
  const found: Repeat[] = []
  let before = ''
  stops.forEach((to, i) => {
    const from = (stops[i - 1] ?? -1) + 1
    const way = new Set<string>()
    let what = 'rows'
    for (const event of run.events.slice(from, to + 1)) {
      if (event.event === 'RowInsert' || event.event === 'RowDelete') way.add(event.event)
      if (!('step' in event) || event.event === 'PlanStep' || event.event === 'JoinChosen') continue
      way.add(`${event.event} ${event.step} ${event.event === 'ConditionTested' ? event.answer : ''}`)
      if (event.event === 'RowGiven' && tables.has(event.step)) what = `rows of ${tables.get(event.step)}`
    }
    const key = [...way].sort().join()
    const last = found.at(-1)
    if (last && key === before && key) Object.assign(last, { to, rows: last.rows + 1 })
    else found.push({ from, to, rows: 1, what })
    before = key
  })
  return found.filter((each) => each.rows > BEFORE + AFTER + 1)
}

/** The stretches that are long at this speed, in stops of the size that was chosen. */
export function stretches(repeats: Repeat[], stops: number[], perSecond: number): Stretch[] {
  return repeats.flatMap((repeat) => {
    const start = stopOf(stops, repeat.from)
    const end = stopOf(stops, repeat.to)
    const perRow = (end - start + 1) / repeat.rows // One row can be several stops.
    const first = start + Math.round(BEFORE * perRow)
    const last = end - Math.round(AFTER * perRow)
    return (last - first) / perSecond > PATIENCE ? [{ first, last, repeat }] : []
  })
}

export interface Move { to: number; wait: number; stretch: Stretch | null; times: number }

/** What Play does next from this stop. */
export function nextMove(stretches: Stretch[], stop: number, perSecond: number): Move {
  const stretch = stretches.find((each) => each.first <= stop && stop < each.last)
  if (!stretch) return { to: stop + 1, wait: 1000 / perSecond, stretch: null, times: 1 }
  const long = stretch.last - stretch.first
  const jump = Math.ceil(long / (SECONDS * PICTURES))
  return {
    to: Math.min(stretch.last, stop + jump),
    wait: 1000 / PICTURES,
    stretch,
    times: Math.round((jump * PICTURES) / perSecond),
  }
}
