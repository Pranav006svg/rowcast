'use client'

// The whole page: the visitor's SQL goes to the engine, and the player shows what it did. Where the
// engine cannot run, the player gets a recording instead, and the page says so.

import { useCallback, useEffect, useRef, useState, useSyncExternalStore } from 'react'
import { Engine, type Answer, type Status } from '../lib/engine.ts'
import { CODE, engineFile, file } from '../lib/place.ts'
import { usePlayer } from '../lib/player.ts'
import { decode, type Example, type Method, type Problem, type Run, type RunFile, type Table } from '../lib/run.ts'
import { plural } from '../lib/words.ts'
import { Editor } from './Editor.tsx'
import { Chosen, Controls, MemoryParts, Outcome, Route } from './Running.tsx'
import { Sql } from './Sql.tsx'

const PHONE = '(max-width: 700px)'

function usePhone(): boolean {
  return useSyncExternalStore(
    (changed) => {
      const query = matchMedia(PHONE)
      query.addEventListener('change', changed)
      return () => query.removeEventListener('change', changed)
    },
    () => matchMedia(PHONE).matches,
    () => false,
  )
}

export function Playground({ examples }: { examples: [Example, ...Example[]] }) {
  const [example, setExample] = useState(examples[0])
  const [text, setText] = useState(example.sql)
  const [method, setMethod] = useState(example.method)
  const [status, setStatus] = useState<Status>('loading')
  const [run, setRun] = useState<Run | null>(null)
  const [problem, setProblem] = useState<Problem | null>(null)
  const [tables, setTables] = useState<Table[]>([])
  const [lost, setLost] = useState(false)
  const [open, setOpen] = useState(false)
  const [typed, setTyped] = useState(false)
  const [fresh, setFresh] = useState(false)
  const library = useRef<Table[]>([])
  const engine = useRef<Engine | null>(null)
  const asked = useRef(0)
  const phone = usePhone()
  const player = usePlayer(run, typed)
  const recorded = status === 'unsupported' || status === 'unreachable'

  const show = useCallback((answer: Answer) => {
    setTables(answer.tables)
    if (!library.current.length) library.current = answer.tables
    if (answer.outcome === 'rows' || answer.outcome === 'changed' || answer.outcome === 'stopped') {
      const next = decode(answer as RunFile)
      // A page can only draw a statement that did something.
      setRun(next.events.length ? next : null)
      setProblem(null)
      setOpen(false) // On a phone, so that the map is in sight.
    } else {
      setRun(null)
      setProblem(answer as Problem)
      setOpen(true)
    }
  }, [])

  const ask = useCallback((sql: string, method: Method | null, typed = false) => {
    const number = ++asked.current
    setFresh(false)
    void engine.current?.run(sql, method).then((answer) => { if (number !== asked.current) return
      setTyped(typed)
      show(answer)
    })
  }, [show])

  // A link can name an example: /rowcast/?run=popular-topics
  useEffect(() => {
    const name = new URLSearchParams(location.search).get('run')
    const first = examples.find((each) => each.id === name) ?? examples[0]
    setExample(first)
    setText(first.sql)
    setMethod(first.method)
    engine.current = new Engine({ worker: engineFile('worker.js'), runtime: engineFile('engine/engine.wasm-runtime.js'), wasm: engineFile('engine/engine.wasm') }, setStatus)
    ask(first.sql, first.method)
    return () => engine.current?.close()
  }, [examples, ask])

  useEffect(() => {
    if (!recorded) return
    const stop = new AbortController()
    setRun(null)
    setLost(false)
    fetch(file(`runs/${example.id}.json`), { signal: stop.signal })
      .then((answer) => {
        if (!answer.ok) throw new Error(`${answer.status}`)
        return answer.json() as Promise<RunFile>
      })
      .then(show)
      .catch(() => { if (!stop.signal.aborted) setLost(true) })
    return () => stop.abort()
  }, [recorded, example, show])

  // The old map and rows are not the answer to the statement that runs now, so they go. Most
  // statements are done before that, and nothing flickers.
  useEffect(() => {
    if (status !== 'running') return
    const timer = setTimeout(() => {
      // The answer may have come in this very moment, and it must stay.
      if (!engine.current?.busy) return
      setRun(null)
      setProblem(null)
    }, 300)
    return () => clearTimeout(timer)
  }, [status])

  const choose = (id: string) => {
    const next = examples.find((each) => each.id === id)
    if (!next) return
    setExample(next)
    setText(next.sql)
    setMethod(next.method)
    setProblem(null)
    history.replaceState(null, '', `?run=${next.id}`)
    if (recorded) setRun(null) // Together with the question, so that no old map stands under it.
    else ask(next.sql, next.method)
  }
  const again = () => {
    engine.current?.reset()
    ask(example.sql, example.method)
  }
  const reset = () => {
    asked.current++ // An answer that is still on its way is about the old library.
    engine.current?.reset()
    setRun(null)
    setProblem(null)
    setTables(library.current)
    setFresh(true)
  }

  const own = text.trim() !== example.sql
  const step = player && player.selected !== null ? player.run.plan[player.selected] : undefined
  const marked = player && player.run.sql === text ? <Sql run={player.run} step={player.selected ?? player.state.active} /> : null
  // What went wrong before says nothing about the statement that runs now.
  const running = status === 'running'
  const stopped = run?.outcome === 'stopped' && !running
  return (
    <main className="playground" data-busy={running || undefined}>
      <div className="intro">
        <header>
          <h1>Rowcast</h1>
          <p className="what">A SQL database I built from scratch in Java</p>
          <p className="who">Pranav Kumar M P <a href={CODE}><span className="long">Code on </span>GitHub</a></p>
        </header>
        <div className="choose">
          <label>
            <span>Example</span>
            <select value={own ? '' : example.id} onChange={(event) => choose(event.target.value)}>
              {own && <option value="">Your own SQL</option>}
              {examples.map((each) => <option key={each.id} value={each.id}>{each.name}</option>)}
            </select>
          </label>
          <button type="button" className="opener" aria-expanded={open} aria-controls="sql-box" onClick={() => setOpen(!open)}>
            {open ? 'Hide the SQL' : recorded ? 'Show the SQL' : 'Write SQL'}
          </button>
        </div>
        <h2 className="question">{own ? 'Your own SQL' : example.question}</h2>
        {recorded ? (
          <div className="recording">
            <p><strong>This is a recording.</strong> {status === 'unsupported'
              ? 'The database needs WebAssembly, and this browser cannot run it. So you see runs that were saved before, and you cannot type your own SQL.'
              : 'The database did not load, perhaps because of the connection. So you see runs that were saved before, and you cannot type your own SQL.'}</p>
            {status === 'unreachable' && <button type="button" onClick={again}>Try again</button>}
          </div>
        ) : <p className="live">Live in your browser, on made-up data.</p>}
        <div id="sql-box" className="sql-box" data-open={open || undefined}>
          {recorded
            ? <pre className="sql">{marked ?? text}</pre>
            : <Editor
                text={text} method={method} problem={running ? null : problem} running={running} ready={status === 'ready'} tables={tables} marked={marked}
                onText={(next) => { setText(next); setProblem(null) }} onMethod={setMethod}
                onRun={() => { if (text.trim()) ask(text, method, true) }} onStop={() => engine.current?.stop()} onReset={reset}
              />}
        </div>
        {stopped && <p className="problem" role="alert">{run.message}</p>}
      </div>

      {player ? (
        <>
          <div className="words">
            <p className="now" aria-live={player.playing ? 'off' : 'polite'}>{player.now}</p>
            {typed && player.stop === player.stops - 1 && run?.outcome === 'rows' && <p><a href="#result">See the result: {plural(run.rowCount, 'row')}</a></p>}
            {step && <Chosen run={player.run} step={step} state={player.state} onClose={() => player.select(null)} />}
          </div>
          <Route player={player} phone={phone} />
          <Outcome player={player} />
          <MemoryParts player={player} />
          <Controls player={player} />
        </>
      ) : (
        <div className="route empty">
          <p role="status">
            {problem ? 'There is no map, because this statement did not run.'
              : fresh ? 'You have a fresh library. Everything that you changed is gone. Run a statement or choose an example.'
              : lost ? 'The recording did not load. Check the connection and reload the page.'
                : recorded ? 'Loading the recording…'
                  : status === 'loading' ? 'Starting the database in your browser. The first time, it has to be downloaded (0.3 MB)…'
                    : 'Running… Press Stop to end it.'}
          </p>
        </div>
      )}

      <footer>
        <p>
          Every picture here is drawn from events that the engine reports while it runs the SQL. The
          library is made up: its members, its loans and most of its books. Some science books are real
          titles by their real authors.
        </p>
        <p>
          The database runs on your device, and nothing you type leaves it. So that it cannot slow your
          device down, a statement may have 5,000 letters, run for 5 seconds and hold 50,000 rows, and
          your copy may grow to 4 MB. If one of these is reached, the page says so and nothing is
          changed. Your changes are gone when you reload the page.
        </p>
        <p className="keys-help">Keys: Ctrl and Enter runs the SQL, space plays and pauses, the left and right arrows go one stop back or on.</p>
      </footer>
    </main>
  )
}
