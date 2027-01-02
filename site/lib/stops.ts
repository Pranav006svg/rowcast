// A run has thousands of events, far too many to step through. So the player moves in stops. A stop
// is a group of neighbouring events, and nothing is left out: the state after a stop counts every
// event in it. The page always says how large the groups are.

import { parents, sources, type Run } from './run.ts'

export type Detail = 'event' | 'move' | 'row'

export const DETAILS: { value: Detail; label: string; meaning: string }[] = [
  { value: 'row', label: 'each row read', meaning: 'One stop is a row read from a table, and everything that happened to it.' },
  { value: 'move', label: 'each move of a row', meaning: 'One stop is a row going from one step to the next.' },
  { value: 'event', label: 'every event', meaning: 'One stop is one event.' },
]

/** Up to here, going through every single event is fine. */
const FEW = 150

export const usualDetail = (run: Run): Detail => (run.events.length <= FEW ? 'event' : 'row')

/** The last event of each stop. Every event belongs to exactly one stop. */
export function stopsFor(run: Run, detail: Detail): number[] {
  const { events, plan } = run
  const last = events.length - 1
  if (detail === 'event') return events.map((_, i) => i)

  const ends = new Set<number>([last])
  const start = events.findIndex((event) => event.event === 'RowAsked')
  if (start > 0) ends.add(start - 1) // Reading the SQL and making the plan is one stop.
  addChanges(run, ends)

  const reading = sources(run)
  const top = parents(plan).indexOf(null)

  events.forEach((event, i) => {
    if (event.event !== 'RowAsked' && event.event !== 'RowGiven' && event.event !== 'RowsEnded') return
    const answered = event.event !== 'RowAsked'
    if (detail === 'move') {
      if (answered) ends.add(i)
      return
    }
    if (!answered && reading.has(event.step)) {
      // The steps ask each other down to the table. That already belongs to the next row.
      let first = i
      while (events[first - 1]?.event === 'RowAsked') first--
      if (first > 0) ends.add(first - 1)
    }
    if (event.event === 'RowsEnded' && reading.has(event.step)) ends.add(i)
    if (answered && event.step === top) ends.add(i)
  })
  return [...ends].sort((a, b) => a - b)
}

/** A change finishes looking for rows before it writes. Then each row written is a stop of its own. */
function addChanges({ events }: Run, ends: Set<number>) {
  events.forEach((event, i) => {
    let first = i
    if (event.event === 'PoolWriteBack' && event.reason === 'FLUSH') {
      if (events[i - 1]?.event === 'PageWrite') return // All pages of a flush are one stop.
    } else if (event.event === 'RowInsert' || event.event === 'RowDelete') {
      // The engine looks for room before it tells that the row is in.
      while (ROOM.has(events[first - 1]?.event ?? '')) first--
    } else return
    if (first > 0) ends.add(first - 1)
  })
}
const ROOM = new Set(['PoolHit', 'PoolMiss', 'PoolEvict', 'PoolNew', 'PageRead', 'PageTaken', 'PoolWriteBack', 'PageWrite'])

/** The stop that this event belongs to. */
export function stopOf(stops: number[], event: number): number {
  const found = stops.findIndex((end) => end >= event)
  return found < 0 ? stops.length - 1 : found
}
