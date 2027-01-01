// Cuts the SQL into pieces that can be marked. Every place comes from the engine: the parser says
// where each word and column is, and every step of the plan says which parts it comes from.

import { leaves, type Run, type Span } from './run.ts'

export interface Piece {
  text: string
  keyword: boolean
  /** The step that reads the table this belongs to, or null. */
  table: number | null
  active: boolean
}

export function marks(run: Run, steps: number[]): Piece[] {
  const active = steps.flatMap((step) => run.plan[step]?.parts ?? [])
  const keywords: Span[] = []
  const tables: (Span & { step: number })[] = []

  // FROM loans l: from then on, l is the line of that step.
  const aliases = new Map<string, number>()
  for (const leaf of leaves(run.plan)) {
    const use = leaf.parts.find((part) => run.sql.slice(part.start, part.end).toLowerCase().includes((leaf.table ?? '').toLowerCase()))
    if (!use) continue
    tables.push({ ...use, step: leaf.step })
    const alias = run.sql.slice(use.start, use.end).split(/\s+/).at(-1)
    if (alias) aliases.set(alias.toLowerCase(), leaf.step)
  }
  for (const event of run.events) {
    if (event.event === 'SqlToken' && event.kind === 'KEYWORD') keywords.push(event)
    if (event.event !== 'SqlNode' || !event.label.startsWith('column ')) continue
    const written = run.sql.slice(event.start, event.end)
    const step = written.includes('.') ? aliases.get(written.split('.')[0]?.toLowerCase() ?? '') : aliases.size === 1 ? leaves(run.plan)[0]?.step : undefined
    if (step !== undefined) tables.push({ start: event.start, end: event.end, step })
  }

  const cuts = new Set([0, run.sql.length])
  for (const span of [...active, ...keywords, ...tables]) cuts.add(span.start).add(span.end)
  const places = [...cuts].sort((a, b) => a - b)
  const within = (span: Span, at: number) => span.start <= at && at < span.end
  return places.slice(0, -1).map((start, i) => ({
    text: run.sql.slice(start, places[i + 1]),
    keyword: keywords.some((span) => within(span, start)),
    table: tables.find((span) => within(span, start))?.step ?? null,
    active: active.some((span) => within(span, start)),
  }))
}
