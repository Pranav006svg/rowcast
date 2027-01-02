import { pageOwner, type Run } from '../lib/run.ts'
import type { State } from '../lib/state.ts'
import { number, plural } from '../lib/words.ts'
import { tableColor } from './color.ts'

/** More pages of one table than this are not drawn one by one. */
const MOST_PAGES = 120

/** The pages that tables and indexes use at this moment. */
const pagesOf = (run: Run, state: State) =>
  [...new Set([...Object.keys(run.owners).map(Number), ...state.taken.keys()])].filter((page) => state.taken.get(page) !== 0).sort((a, b) => a - b)

/** The buffer pool: which pages are in memory, and in which place. */
export function Pool({ run, state }: { run: Run; state: State }) {
  return (
    <section className="pool" aria-labelledby="pool-title">
      <h2 id="pool-title">Pages in memory</h2>
      <p>
        Room for {run.frames} of the file’s {number(pagesOf(run, state).length)}. Found here {plural(state.hits, 'time')}, read from the file {plural(state.reads, 'time')}{state.writes > 0 && `, written to it ${plural(state.writes, 'time')}`}.
      </p>
      <ol>
        {state.pool.map((frame, i) => {
          if (frame.page === null) return <li key={i}><strong>–</strong><span>empty</span></li>
          const owner = pageOwner(run, frame.page, state.taken)
          const newest = i === state.newest
          return (
            <li key={i} data-new={newest || undefined} style={{ borderTopColor: tableColor(run.plan, owner.table) ?? 'var(--rule)' }}>
              <strong>{frame.page}</strong>
              <span>{owner.table ?? 'other'}{owner.index ? ' index' : ''}</span>
              {newest && <em>{frame.how === 'miss' ? 'from file' : frame.how === 'new' ? 'new page' : 'used'}</em>}
            </li>
          )
        })}
      </ol>
    </section>
  )
}

/** All pages of the file, by what they belong to. */
export function FilePages({ run, state }: { run: Run; state: State }) {
  const groups = new Map<string, { table: string | null; pages: number[] }>()
  for (const page of pagesOf(run, state)) {
    const { table, index } = pageOwner(run, page, state.taken)
    const name = table === null ? 'other' : index ? `${table} index` : table
    const group = groups.get(name) ?? { table, pages: [] }
    group.pages.push(page)
    groups.set(name, group)
  }
  const used = run.plan.flatMap((step) => step.table ?? [])
  const place = (table: string | null) => (table === null ? 99 : used.includes(table) ? used.indexOf(table) : 50)
  const sorted = [...groups].sort(([a, x], [b, y]) => place(x.table) - place(y.table) || a.localeCompare(b))
  const inMemory = new Set(state.pool.map((frame) => frame.page))
  return (
    <section className="file" aria-labelledby="file-title">
      <h2 id="file-title">Pages in the file</h2>
      <p>Filled pages are in memory too.{state.lastRead !== null && ` The last one read was page ${state.lastRead}.`}</p>
      <dl>
        {sorted.map(([name, { table, pages }]) => (
          <div key={name}>
            <dt>{name}</dt>
            <dd style={{ '--line': tableColor(run.plan, table) ?? 'var(--edge)' } as React.CSSProperties}>
              {(pages.length > MOST_PAGES ? pages.filter((page) => inMemory.has(page)) : pages).map((page) => (
                <span key={page} data-in={inMemory.has(page) || undefined} data-last={page === state.lastRead || undefined}>
                  {page}<span className="hidden">{inMemory.has(page) ? ', in memory' : ''} </span>
                </span>
              ))}
              {pages.length > MOST_PAGES && <small>{number(pages.length - pages.filter((page) => inMemory.has(page)).length)} more are only in the file</small>}
            </dd>
          </div>
        ))}
      </dl>
    </section>
  )
}
