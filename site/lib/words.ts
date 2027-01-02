// Says in plain English what happened. Only values from the events are used.

import { parents, sources as sourcesOf, type Kind, type PlanStep, type Run, type TraceEvent } from './run.ts'
import { short } from './layout.ts'
import type { State } from './state.ts'

export const number = (n: number) => n.toLocaleString('en')
export const plural = (n: number, one: string, many = `${one}s`) => `${number(n)} ${n === 1 ? one : many}`

/** A value without the quotes that SQL needs. */
export const shown = (value: string) => (/^'.*'$/s.test(value) ? value.slice(1, -1).replaceAll("''", "'") : value)

const TITLES: Record<Kind, (table: string) => string> = {
  SCAN: (table) => `Read ${table}`,
  INDEX: (table) => `Look up ${table}`,
  JOIN: (table) => `Join ${table}`,
  FILTER: () => 'Filter',
  GROUP: () => 'Group',
  HAVING: () => 'Filter groups',
  SORT: () => 'Sort',
  COLUMNS: () => 'Pick columns',
  LIMIT: () => 'Limit',
}
export const title = (step: PlanStep) => TITLES[step.kind](short(step.table ?? ''))

/** The line under the name of a station. */
export function countOf(run: Run, state: State, step: PlanStep): string {
  const given = state.given[step.step] ?? 0
  const below = state.given[step.below[0] ?? -1] ?? 0
  switch (step.kind) {
    case 'FILTER':
    case 'HAVING': return `kept ${number(given)} of ${number(below)}`
    case 'GROUP': return plural(state.held[step.step] ?? 0, 'group')
    case 'SORT': return given ? `gave ${number(given)} of ${number(below)}` : `holds ${number(below)}`
    default: return plural(given, 'row')
  }
}

function describe(run: Run, step: PlanStep, values: string[], most = 3): string {
  const columns = run.tables.find((table) => table.name === step.table)?.columns ?? []
  return values.slice(0, most).map((value, i) => `${columns[i] ?? ''} ${shown(value)}`.trim()).join(', ')
}

const list = (words: string[]) => (words.length < 2 ? words.join('') : `${words.slice(0, -1).join(', ')} and ${words.at(-1)}`)
const key = (values: string[]) => list(values.map(shown))

/** One event. */
export function sentence(run: Run, event: TraceEvent): string {
  const step = 'step' in event ? run.plan[event.step] : undefined
  const name = step ? title(step) : ''
  switch (event.event) {
    case 'SqlToken': return event.kind === 'END' ? 'The parser reached the end of the SQL.' : `The parser read “${event.value}”.`
    case 'SqlNode': return `The parser finished a part of the SQL: ${event.label}.`
    case 'PlanStep': return `The planner added a step: ${event.label}.`
    case 'JoinChosen': return `${name} will use a ${event.method}, because ${event.why}.`
    case 'RowAsked': return `${name} was asked for its next row.`
    case 'RowsEnded': return `${name} has no more rows.`
    case 'StepRestarted': return `${name} starts again from the first row.`
    case 'RowGiven':
      if (step && step.below.length === 0) return `${name} found a row: ${describe(run, step, event.values)}.`
      return `${name} passed on a row.`
    case 'IndexSearched': return `${name} searches the index for ${shown(event.key)}.`
    case 'TreeVisit': return `The search reached page ${event.page} of the index${event.level === 0 ? ', a leaf' : ''}.`
    case 'PoolHit': return `Page ${event.page} was already in memory.`
    case 'PoolMiss': return `Page ${event.page} is not in memory and gets place ${event.frame + 1}.`
    case 'PoolEvict': return `Page ${event.page} left memory to make room.`
    case 'PageRead': return `Page ${event.page} was read from the file.`
    case 'HashStored': return event.rows ? `${name} stored the row under ${key(event.key)}.` : 'The row was thrown away, because its key is NULL.'
    case 'HashSearched': return `${name} looked for ${key(event.key)} and found ${plural(event.rows, 'row')}.`
    case 'ConditionTested': return `${event.condition} is ${event.answer.toLowerCase()}.`
    case 'RowGrouped': return `The row went into ${event.isNew ? 'a new group' : 'the group'}${event.keys.length ? `, ${key(event.keys)}` : ''}.`
    case 'PageWrite': return `Page ${event.page} was written to the file.`
    case 'PoolNew': return `Page ${event.page} is new and gets place ${event.frame + 1}.`
    case 'PoolWriteBack': return `Page ${event.page} was changed in memory, so it goes back to the file.`
    case 'PageTaken': return `Page ${event.page} ${event.reused ? 'was free and is used again' : 'was added to the file'}.`
    case 'PageFreed': return `Page ${event.page} is free now.`
    case 'RowInsert': return `A row was written to page ${event.page}. It takes ${event.bytes} bytes.`
    case 'RowDelete': return `The old row in page ${event.page} was marked as deleted.`
    case 'TreeInsert': return `The index got the key ${shown(event.key)}, in page ${event.page}.`
    case 'TreeDelete': return `The index lost the key ${shown(event.key)}, in page ${event.page}.`
    case 'TreeSplit': return `Page ${event.page} of the index was full and became two, pages ${event.left} and ${event.right}.`
    case 'TreeBorrow': return `Page ${event.to} of the index was too empty and got ${plural(event.keys, 'key')} from page ${event.from}.`
    case 'TreeMerge': return `Pages ${event.kept} and ${event.freed} of the index became one.`
    case 'TreeShrink': return `The index is one level less high.`
    case 'TreeNode': return `Page ${event.page} of the index now holds ${plural(event.keys.length, 'key')}.`
    case 'JoinAlone': return event.kept ? 'The row found no partner and is kept, with NULLs.' : 'The row found no partner and is dropped.'
  }
}

/** A stop that writes: a row with its index entries, or all changed pages at the end. */
function changed(events: TraceEvent[]): string | null {
  const written = events.filter((event) => event.event === 'PageWrite').length
  if (events.some((event) => event.event === 'PoolWriteBack' && event.reason === 'FLUSH')) {
    return `The change is done. ${plural(written, 'page')} that ${written === 1 ? 'was' : 'were'} changed in memory went back to the file.`
  }
  const row = events.find((event) => event.event === 'RowInsert' || event.event === 'RowDelete')
  if (!row) return null
  const said = [sentence({} as Run, row)]
  const keys = events.filter((event) => event.event === 'TreeInsert').length
  const splits = events.filter((event) => event.event === 'TreeSplit')
  if (row.event === 'RowInsert' && keys + splits.length) said.push(`The ${keys + splits.length > 1 ? 'indexes know' : 'index knows'} where it is.`)
  for (const split of splits) said.push(sentence({} as Run, split))
  return said.join(' ')
}

/** A whole stop: where its row came from and how far it got. */
export function story(run: Run, from: number, to: number): string {
  const events = run.events.slice(from, to + 1)
  const last = events.at(-1)
  if (!last) return ''
  if (events.length === 1) return sentence(run, last)
  const change = changed(events)
  if (change) return change
  if (!events.some((event) => 'step' in event && event.event !== 'PlanStep' && event.event !== 'JoinChosen')) {
    return run.plan.length ? `The parser read the SQL, and the planner made ${plural(run.plan.length, 'step')}.` : 'The parser read the SQL.'
  }
  const above = parents(run.plan)
  const top = above.indexOf(null)
  const sources = sourcesOf(run)
  const said: string[] = []
  const first = events.find((event) => event.event === 'RowGiven' && sources.has(event.step))
  const source = first && 'step' in first ? run.plan[first.step] : undefined
  if (first?.event === 'RowGiven' && source) said.push(`From ${source.table}: ${describe(run, source, first.values)}.`)

  const joined = [...new Set(events.flatMap((event) =>
    event.event === 'RowGiven' && run.plan[event.step]?.kind === 'JOIN' ? [run.plan[event.step]?.table ?? ''] : []))]
  if (joined.length) said.push(`${source ? 'It' : 'The row that was waiting'} was joined with ${list(joined)}.`)

  const ended = events.find((event) => event.event === 'RowsEnded' && sources.has(event.step))
  const stored = events.findLast((event) => event.event === 'HashStored')
  const grouped = events.findLast((event) => event.event === 'RowGrouped')
  const alone = events.findLast((event) => event.event === 'JoinAlone')
  const filters = (step: number) => run.plan[step]?.kind === 'FILTER' || run.plan[step]?.kind === 'HAVING'
  const refused = events.findLast((event) => event.event === 'ConditionTested' && event.answer !== 'TRUE' && filters(event.step))
  const sorted = events.filter((event) => {
    const next = event.event === 'RowGiven' ? above[event.step] : null
    return next != null && run.plan[next]?.kind === 'SORT'
  })
  const result = last.event === 'RowGiven' && last.step === top
  if (stored) said.push(sentence(run, stored))
  if (alone?.event === 'JoinAlone') {
    said.push(`It found no partner in ${run.plan[alone.step]?.table} and is ${alone.kept ? 'kept, with NULLs' : 'dropped'}.`)
  }
  if (grouped) said.push(sentence(run, grouped))
  else if (result) said.push('A row of the result is ready.')
  else if (sorted.length) {
    const passed = run.plan.some((step) => filters(step.step)) ? ' passed every condition and' : ''
    if (sorted.length === 1 && said.length) said.push(`It${passed} waits in Sort.`)
    else said.push(`${plural(sorted.length, 'row')}${passed} ${sorted.length === 1 ? 'waits' : 'wait'} in Sort.`)
  } else if (refused?.event === 'ConditionTested') {
    said.push(`Dropped, because ${refused.condition} is ${refused.answer.toLowerCase()}.`)
  }
  if (ended) said.push(sentence(run, ended))
  return said.length ? said.join(' ') : sentence(run, last)
}

/** Why there is no result yet. */
export function waiting(run: Run, state: State): string {
  // The first one that has given nothing yet: with both, Sort waits for Group.
  const blocking = run.plan.find((step) => (step.kind === 'SORT' || step.kind === 'GROUP') && !state.given[step.step])
  if (!blocking) return 'Rows appear here as soon as the last step gives them.'
  const has = state.given[blocking.below[0] ?? -1] ?? 0
  const did = blocking.kind === 'SORT' ? 'It holds' : 'It has counted'
  return `${title(blocking)} needs every row before it can give its first one. ${did} ${number(has)} so far.`
}
