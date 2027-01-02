// Makes plans as the engine makes them, for any number of tables, and reads the recorded runs.
import { readFileSync } from 'node:fs'
import { decode, type Kind, type PlanStep, type Run, type RunFile, type RunSummary } from '../../lib/run.ts'

const folder = new URL('../../public/runs/', import.meta.url)
const read = (name: string): unknown => JSON.parse(readFileSync(new URL(name, folder), 'utf8'))
export const index = read('index.json') as RunSummary[]
export const runs: (Run & { id: string })[] = index.map(({ id }) => ({ ...decode(read(`${id}.json`) as RunFile), id }))
export function run(id: string): Run {
  const found = runs.find((each) => each.id === id)
  if (!found) throw new Error(`no run ${id}`)
  return found
}

const TABLES = ['loans', 'members', 'books', 'authors', 'branches', 'cities', 'publishers', 'countries']

/** Lookup is the number of the table that is read through an index, or null. */
export function makePlan(tables: number, tail: Kind[], lookup: number | null = null): PlanStep[] {
  const plan: PlanStep[] = []
  const add = (kind: Kind, table: string | null, below: number[]) => {
    plan.push({ event: 'PlanStep', step: plan.length, below, kind, table, tree: kind === 'INDEX' ? 3 : 0, label: kind, parts: [{ start: 0, end: 1 }] })
    return plan.length - 1
  }
  let top = add(lookup === 0 ? 'INDEX' : 'SCAN', TABLES[0] ?? '', [])
  for (let i = 1; i < tables; i++) {
    const right = add(lookup === i ? 'INDEX' : 'SCAN', TABLES[i] ?? '', [])
    top = add('JOIN', TABLES[i] ?? '', [top, right])
  }
  for (const kind of tail) top = add(kind, null, [top])
  return plan
}
