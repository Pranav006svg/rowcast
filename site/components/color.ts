import { leaves, type PlanStep } from '../lib/run.ts'

const COLORS = 6

/** The colour of the line that this step reads. Lines get their colours in the order of the SQL. */
export function lineColor(plan: PlanStep[], step: number | null): string {
  const place = leaves(plan).findIndex((leaf) => leaf.step === step)
  return place >= 0 && place < COLORS ? `var(--line-${place + 1})` : 'var(--line-more)'
}

/** The colour of a table, or null if the query does not read it. */
export function tableColor(plan: PlanStep[], table: string | null): string | null {
  const leaf = leaves(plan).find((step) => step.table === table)
  return leaf ? lineColor(plan, leaf.step) : null
}
