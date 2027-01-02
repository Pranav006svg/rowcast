// A recorded run of the engine: what was there before, and every event that followed. The names are
// those of TraceEvent.java. The site shows nothing that is not in here.

export interface Span { start: number; end: number }

export type Kind = 'SCAN' | 'INDEX' | 'JOIN' | 'FILTER' | 'GROUP' | 'HAVING' | 'SORT' | 'COLUMNS' | 'LIMIT'

export interface PlanStep {
  event: 'PlanStep'
  step: number
  below: number[]
  kind: Kind
  table: string | null
  tree: number
  label: string
  parts: Span[]
  /** How many rows the engine expects. It cannot say yet, so this is never there (Day 12). */
  forecast?: number
}

export type TraceEvent =
  | PlanStep
  | { event: 'SqlToken'; kind: string; value: string; start: number; end: number }
  | { event: 'SqlNode'; label: string; start: number; end: number }
  | { event: 'JoinChosen'; step: number; method: string; why: string }
  | { event: 'RowAsked'; step: number }
  | { event: 'RowGiven'; step: number; values: string[] }
  | { event: 'RowsEnded'; step: number }
  | { event: 'StepRestarted'; step: number }
  | { event: 'ConditionTested'; step: number; condition: string; answer: 'TRUE' | 'FALSE' | 'UNKNOWN' }
  | { event: 'HashStored'; step: number; key: string[]; rows: number }
  | { event: 'HashSearched'; step: number; key: string[]; rows: number }
  | { event: 'IndexSearched'; step: number; key: string }
  | { event: 'RowGrouped'; step: number; keys: string[]; isNew: boolean }
  | { event: 'JoinAlone'; step: number; kept: boolean }
  | { event: 'PageRead'; page: number }
  | { event: 'PoolHit'; page: number; frame: number }
  | { event: 'PoolMiss'; page: number; frame: number }
  | { event: 'PoolEvict'; page: number; frame: number }
  | { event: 'TreeVisit'; tree: number; page: number; level: number }

export interface Table {
  name: string
  columns: string[]
  page: number
  indexes: { column: string; primaryKey: boolean; root: number }[]
}

export interface TreeNode { tree: number; page: number; level: number; keys: string[]; children: number[] }

interface Before {
  sql: string
  frames: number
  tables: Table[]
  owners: Record<string, number>
  pool: Record<string, number>
  nodes: TreeNode[]
  columns: string[]
  /** The first rows of the result. */
  rows: string[][]
  rowCount: number
  /** How many events the run had. The file may hold only the first ones. */
  total: number
}

/** As it is in the file: each event is a list, and fields says what its parts are called. */
export interface RunFile extends Before {
  fields: Record<string, string[]>
  events: unknown[][]
}

export interface Run extends Before {
  events: TraceEvent[]
  plan: PlanStep[]
}

export interface RunSummary { id: string; name: string; question: string; sql: string }

export function decode({ fields, events, ...before }: RunFile): Run {
  const named = events.map(([event, ...values]) => {
    const names = fields[String(event)]
    if (!names) throw new Error(`the file does not say what ${String(event)} holds`)
    return Object.fromEntries([['event', event], ...names.map((name, i) => [name, values[i]])]) as unknown as TraceEvent
  })
  return { ...before, events: named, plan: named.filter((event) => event.event === 'PlanStep') }
}

/** The step that asks this one for its rows, or null for the top. */
export function parents(plan: PlanStep[]): (number | null)[] {
  const above: (number | null)[] = plan.map(() => null)
  for (const step of plan) for (const below of step.below) above[below] = step.step
  return above
}

/** The steps that read a table, in the order of the SQL. Each is a line of the map. */
export const leaves = (plan: PlanStep[]) => plan.filter((step) => step.below.length === 0)

/**
 * The steps that read a table once, from start to end. The right side of a nested loop or an index
 * join is read again for each row on the left, so it is not one of them.
 */
export function sources({ plan, events }: Run): Set<number> {
  const right = new Set(plan.filter((step) => step.kind === 'JOIN').map((join) => join.below[1]))
  // An index on the right of a join is searched for one value from the left each time.
  const found = new Set(leaves(plan).filter((leaf) => leaf.kind === 'SCAN' || !right.has(leaf.step)).map((leaf) => leaf.step))
  for (const event of events) if (event.event === 'StepRestarted') found.delete(event.step)
  return found
}

/** Who owns a page: a table, and whether it is one of its index pages. */
export function pageOwner(run: Run, page: number): { table: string | null; index: boolean } {
  const owner = run.owners[page]
  for (const table of run.tables) {
    if (table.page === owner) return { table: table.name, index: false }
    if (table.indexes.some((index) => index.root === owner)) return { table: table.name, index: true }
  }
  return { table: null, index: false }
}
