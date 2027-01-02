import { useRef, type ReactNode } from 'react'
import type { Method, Problem, Table } from '../lib/run.ts'

const METHODS: { value: Method | ''; name: string }[] = [
  { value: '', name: 'let Rowcast choose' },
  { value: 'NESTED_LOOP', name: 'nested loop' },
  { value: 'HASH', name: 'hash table' },
  { value: 'INDEX', name: 'index' },
]

/** The engine's words begin small, because it puts the place before them. */
const sentenceOf = (words: string) => `${words.charAt(0).toUpperCase()}${words.slice(1)}${/[.?!)]$/.test(words) ? '' : '.'}`

interface Props {
  text: string
  method: Method | null
  problem: Problem | null
  running: boolean
  ready: boolean
  tables: Table[]
  /** The same text with its marks, or null if it was changed since it ran. */
  marked: ReactNode | null
  onText: (text: string) => void
  onMethod: (method: Method | null) => void
  onRun: () => void
  onStop: () => void
  onReset: () => void
}

/**
 * The SQL, to read and to write. The letters that can be seen are in a layer behind the text field,
 * because a text field cannot mark a part of its text. Both have the same type and the same width,
 * so every letter of one stands on the same letter of the other.
 */
export function Editor({ text, method, problem, running, ready, tables, marked, onText, onMethod, onRun, onStop, onReset }: Props) {
  const field = useRef<HTMLTextAreaElement>(null)
  const wrong = problem?.start !== undefined && problem.end !== undefined
  // The advice comes first, because it is what helps.
  const advice = problem?.message.match(/ (Did you mean .+\?)$/)?.[1]
  const rest = advice ? problem?.message.slice(0, -advice.length - 1) : problem?.message
  const start = problem?.start ?? 0
  const end = Math.max(start, problem?.end ?? 0)
  return (
    <form onSubmit={(event) => { event.preventDefault(); onRun() }}>
      <div className="editor">
        <pre className="sql" aria-hidden="true">
          {wrong ? <>{text.slice(0, start)}<mark className="wrong">{text.slice(start, end) || ' '}</mark>{text.slice(end)}</> : marked ?? text}
          {'\n'}
        </pre>
        <textarea
          ref={field} className="sql" value={text} aria-label="Your SQL" aria-invalid={wrong || undefined} aria-describedby={problem ? 'problem' : undefined}
          spellCheck={false} autoCapitalize="off" autoCorrect="off" autoComplete="off"
          onChange={(event) => onText(event.target.value)}
          onKeyDown={(event) => {
            if (event.key !== 'Enter' || !(event.ctrlKey || event.metaKey)) return
            event.preventDefault()
            onRun()
          }}
        />
      </div>
      {problem && (
        <div id="problem" className="problem" role="alert">
          {(problem.place || advice) && <strong>{[problem.place, advice].filter(Boolean).join('. ')}</strong>}
          <p>{sentenceOf(rest ?? '')}</p>
        </div>
      )}
      <div className="do">
        <button type="submit" className="run" disabled={running || !text.trim()}>{ready || running ? 'Run' : 'Run when ready'}</button>
        <button type="button" onClick={onStop} disabled={!running}>Stop</button>
        <button type="button" onClick={onReset} title="Throws away your changes and gives you a fresh library">Reset</button>
      </div>
      <label>
        <span>Join with</span>
        <select value={method ?? ''} onChange={(event) => onMethod((event.target.value || null) as Method | null)}>
          {METHODS.map((each) => <option key={each.value} value={each.value}>{each.name}</option>)}
        </select>
      </label>
      {tables.length > 0 && (
        <details className="tables">
          <summary>Tables you can use</summary>
          <dl>
            {tables.map((table) => (
              <div key={table.name}>
                <dt>{table.name}</dt>
                <dd>{table.columns.map((column, i) => <span key={column}>{i > 0 && ', '}{column} <small>{table.types[i]?.toLowerCase()}</small></span>)}</dd>
              </div>
            ))}
          </dl>
          <p>You can also INSERT, UPDATE, DELETE and CREATE TABLE. It is your own copy.</p>
        </details>
      )}
    </form>
  )
}
