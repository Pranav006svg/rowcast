import { firstShown, MOST_CHILDREN } from '../lib/layout.ts'
import { pageOwner, type Run } from '../lib/run.ts'
import type { State } from '../lib/state.ts'
import { shown } from '../lib/words.ts'
import { tableColor } from './color.ts'

/** The last search in an index, for plans that search several. One index is drawn on the map. */
export function TreePath({ run, state }: { run: Run; state: State }) {
  const search = state.search
  const table = search ? pageOwner(run, search.tree, state.taken).table : null
  const column = run.tables.flatMap((each) => each.indexes).find((index) => index.root === search?.tree)?.column
  const color = tableColor(run.plan, table) ?? 'var(--edge)'
  return (
    <section className="tree-path" aria-labelledby="tree-title">
      <h2 id="tree-title">Last index search</h2>
      {!search ? <p>No index was searched yet.</p> : (
        <>
          <p>In {table}, by {column}{search.key ? `, for ${shown(search.key)}` : ''}.</p>
          <ol>
            {search.pages.map((page, level) => {
              const node = run.nodes.find((each) => each.page === page)
              const children = node?.children ?? []
              const taken = children.indexOf(search.pages[level + 1] ?? -1)
              const first = firstShown(children.length, Math.max(0, taken))
              return (
                <li key={page}>
                  <strong>{level === 0 ? 'Root' : children.length ? 'Inner page' : 'Leaf'}, page {page}</strong>
                  {children.length > 0 ? (
                    <span className="children">
                      {children.slice(first, first + MOST_CHILDREN).map((child, i) => (
                        <span key={child} className={first + i === taken ? 'taken' : undefined} style={{ borderColor: first + i === taken ? color : undefined }}>{child}</span>
                      ))}
                      {children.length > MOST_CHILDREN && <span className="rest">{MOST_CHILDREN} of {children.length} pages below it</span>}
                    </span>
                  ) : <span>keys {shown(node?.keys[0] ?? '')} to {shown(node?.keys.at(-1) ?? '')}</span>}
                </li>
              )
            })}
          </ol>
        </>
      )}
    </section>
  )
}
