// What the engine looks like after an event. It is worked out from the events alone, always from
// the first one, so going back is as exact as going forward.

import { sources, type Run } from './run.ts'

export interface Frame { page: number | null; how: 'hit' | 'miss' | 'new' | null }

export interface State {
  asked: number[]
  given: number[]
  /** Rows kept by a hash join, or groups made, for each step. */
  held: number[]
  /**
   * The step that did something last. In a stop with many events it is the one that the row reached,
   * because after that the steps below are often busy with the next row. Null while planning.
   */
  active: number | null
  /** The row on its way: from which step, and its values. Sort and Group take rows in for good. */
  row: { step: number; values: string[] } | null
  /** Steps that passed a row upwards during this stop. */
  moved: Set<number>
  pool: Frame[]
  newest: number | null
  hits: number
  reads: number
  /** Pages found in memory and read from the file during this stop. */
  stopHits: number
  stopReads: number
  lastRead: number | null
  /** The last search in a tree: the pages it went through, from the root down. */
  search: { tree: number; pages: number[]; key: string | null } | null
  result: string[][]
  /** Pages written to the file. */
  writes: number
  /** Pages that got an owner during the run, or 0 if they lost theirs. */
  taken: Map<number, number>
}

export function stateAt(run: Run, event: number, stopStart = event): State {
  const steps = run.plan.length
  const zeros = () => Array<number>(steps).fill(0)
  const state: State = {
    asked: zeros(), given: zeros(), held: zeros(), active: null, row: null, moved: new Set(),
    pool: Array.from({ length: run.frames }, (_, frame) => ({ page: run.pool[frame] ?? null, how: null })),
    newest: null, hits: 0, reads: 0, stopHits: 0, stopReads: 0, lastRead: null, search: null, result: [],
    writes: 0, taken: new Map(),
  }
  const add = (counts: number[], step: number) => { counts[step] = (counts[step] ?? 0) + 1 }
  const isTop = new Set(run.plan.map((step) => step.step))
  for (const step of run.plan) for (const below of step.below) isTop.delete(below)
  let level = -1
  let reached = -1
  let changing = false // From here on a search is for writing, not for finding rows.
  const reading = sources(run)
  const keeps = (step: number) => run.plan[step]?.kind === 'SORT' || run.plan[step]?.kind === 'GROUP'

  for (let i = 0; i <= event; i++) {
    const e = run.events[i]
    if (!e) break
    const now = i >= stopStart
    if (e.event !== 'PlanStep' && e.event !== 'JoinChosen' && 'step' in e) state.active = e.step
    if (now && (e.event === 'RowGiven' || e.event === 'ConditionTested' || e.event === 'HashStored' || e.event === 'RowGrouped')) {
      reached = Math.max(reached, e.step) // A step always has a higher number than those below it.
    }
    switch (e.event) {
      case 'RowAsked':
        add(state.asked, e.step)
        if (reading.has(e.step)) state.row = null
        break
      case 'RowsEnded': if (keeps(e.step) || reading.has(e.step)) state.row = null; break
      case 'RowGiven':
        add(state.given, e.step)
        if (now) state.moved.add(e.step)
        if (reading.has(e.step)) state.row = { step: e.step, values: e.values }
        if (keeps(e.step)) state.row = null
        if (isTop.has(e.step)) state.result.push(e.values)
        break
      case 'HashStored': if (e.rows > 0) add(state.held, e.step); break
      case 'RowGrouped': if (e.isNew) add(state.held, e.step); break
      case 'IndexSearched':
        state.search = { tree: run.plan[e.step]?.tree ?? 0, pages: [], key: e.key }
        level = Infinity
        break
      case 'RowInsert':
      case 'RowDelete':
        changing = true
        state.active = null
        state.row = null
        break
      case 'TreeVisit':
        if (changing) break
        // A search goes down. If it does not, a new one has begun.
        if (!state.search || state.search.tree !== e.tree || e.level >= level) {
          state.search = { tree: e.tree, pages: [], key: state.search?.tree === e.tree && !state.search.pages.length ? state.search.key : null }
        }
        state.search.pages.push(e.page)
        level = e.level
        break
      case 'PoolHit':
        state.hits++
        if (now) state.stopHits++
        state.pool[e.frame] = { page: e.page, how: 'hit' }
        state.newest = e.frame
        break
      case 'PoolMiss':
        // The page that was here leaves. The engine reports that next, as PoolEvict.
        state.pool[e.frame] = { page: e.page, how: 'miss' }
        state.newest = e.frame
        break
      case 'PoolNew':
        state.pool[e.frame] = { page: e.page, how: 'new' }
        state.newest = e.frame
        break
      case 'PageWrite': state.writes++; break
      case 'PageTaken': state.taken.set(e.page, e.owner); break
      case 'PageFreed': state.taken.set(e.page, 0); break
      case 'PageRead':
        state.reads++
        if (now) state.stopReads++
        state.lastRead = e.page
        break
    }
  }
  if (event > stopStart && reached >= 0) state.active = reached
  return state
}
