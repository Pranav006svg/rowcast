'use client'

// The whole page. One number, the current stop, decides what every part shows, so the SQL, the map,
// the result and the memory can never disagree.

import { useEffect, useLayoutEffect, useMemo, useRef, useState, useSyncExternalStore } from 'react'
import { decode, type PlanStep, type Run, type RunFile, type RunSummary } from '../lib/run.ts'
import { stateAt, type State } from '../lib/state.ts'
import { DETAILS, stopOf, stopsFor, usualDetail, type Detail } from '../lib/stops.ts'
import { number, plural, shown, story, title, waiting } from '../lib/words.ts'
import { FilePages, Pool } from './Memory.tsx'
import { RouteMap } from './RouteMap.tsx'
import { Sql } from './Sql.tsx'
import { TreePath } from './TreePath.tsx'

const SPEEDS = [{ name: 'Slow', stops: 2 }, { name: 'Medium', stops: 10 }, { name: 'Fast', stops: 50 }]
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

export function Playground({ runs }: { runs: RunSummary[] }) {
  const [id, setId] = useState(runs[0]?.id ?? '')
  const [run, setRun] = useState<Run & { id: string } | null>(null)
  const [failed, setFailed] = useState(false)
  const summary = runs.find((each) => each.id === id)

  // A link can name a run: /?run=popular-topics
  useEffect(() => {
    const named = new URLSearchParams(location.search).get('run')
    if (named && runs.some((each) => each.id === named)) setId(named)
  }, [runs])

  useEffect(() => {
    const stop = new AbortController()
    setRun(null)
    setFailed(false)
    fetch(`runs/${id}.json`, { signal: stop.signal })
      .then((answer) => {
        if (!answer.ok) throw new Error(`${answer.status}`)
        return answer.json() as Promise<RunFile>
      })
      .then((file) => setRun({ ...decode(file), id }))
      .catch(() => { if (!stop.signal.aborted) setFailed(true) })
    return () => stop.abort()
  }, [id])

  const choose = (next: string) => {
    setId(next)
    history.replaceState(null, '', `?run=${next}`)
  }

  const head = (
    <>
      <header>
        <h1>Rowcast</h1>
        <label>
          <span>Query</span>
          <select value={id} onChange={(event) => choose(event.target.value)}>
            {runs.map((each) => <option key={each.id} value={each.id}>{each.name}</option>)}
          </select>
        </label>
      </header>
      <h2 className="question">{summary?.question}</h2>
      <p className="made-up">A real run of the engine on a made-up library.</p>
    </>
  )
  if (run && run.id === id) return <Running key={id} run={run} head={head} />
  return (
    <main className="playground">
      <div className="intro">
        {head}
        <pre className="sql">{summary?.sql}</pre>
        <p className="now" role="status">{failed ? 'The recording did not load. Check the connection and reload the page.' : 'Loading the recording…'}</p>
      </div>
    </main>
  )
}

function Running({ run, head }: { run: Run; head: React.ReactNode }) {
  const [detail, setDetail] = useState<Detail>(() => usualDetail(run))
  const [stop, setStop] = useState(0)
  const [playing, setPlaying] = useState(false)
  const [speed, setSpeed] = useState(1)
  const [selected, setSelected] = useState<number | null>(null)
  const [sqlOpen, setSqlOpen] = useState(false)
  const phone = usePhone()

  const stops = useMemo(() => stopsFor(run, detail), [run, detail])
  const last = stops.length - 1
  const from = (stops[stop - 1] ?? -1) + 1
  const to = stops[stop] ?? 0
  const state = useMemo(() => stateAt(run, to, from), [run, to, from])
  const now = story(run, from, to)

  useEffect(() => {
    if (!playing) return
    const timer = setInterval(() => setStop((at) => Math.min(last, at + 1)), 1000 / (SPEEDS[speed]?.stops ?? 1))
    return () => clearInterval(timer)
  }, [playing, speed, last])
  useEffect(() => { if (stop === last) setPlaying(false) }, [stop, last])

  const go = (to: number) => {
    setPlaying(false)
    setStop(Math.max(0, Math.min(last, to)))
  }
  const play = () => {
    if (!playing && stop === last) setStop(0)
    setPlaying(!playing)
  }

  // The keys work anywhere on the page, except where a control has its own use for them.
  const keys = useRef({ go, play, stop })
  useEffect(() => { keys.current = { go, play, stop } })
  // Before the page is painted, so that no key is lost once the map can be seen.
  useLayoutEffect(() => {
    const pressed = (event: KeyboardEvent) => {
      if (event.ctrlKey || event.metaKey || event.altKey) return
      const target = event.target instanceof Element ? event.target : null
      if (event.key === 'Escape') return setSelected(null)
      if (target?.closest('input, select, textarea')) return
      const { go, play, stop } = keys.current
      if (event.key === 'ArrowRight') go(stop + 1)
      else if (event.key === 'ArrowLeft') go(stop - 1)
      else if (event.key === ' ' && !target?.closest('button, a, [role=button]')) play()
      else return
      event.preventDefault()
    }
    addEventListener('keydown', pressed)
    return () => removeEventListener('keydown', pressed)
  }, [])

  const changeDetail = (next: Detail) => {
    setPlaying(false)
    setDetail(next)
    setStop(stopOf(stopsFor(run, next), to)) // Stays at the same event.
  }

  const step = selected === null ? undefined : run.plan[selected]
  const indexes = run.plan.filter((each) => each.kind === 'INDEX').length
  return (
    <main className="playground">
      <div className="intro">
        {head}
        <div className="sql-box" data-open={sqlOpen || undefined}>
          <button type="button" aria-expanded={sqlOpen} aria-controls="sql" onClick={() => setSqlOpen(!sqlOpen)}>{sqlOpen ? 'Hide the SQL' : 'Show the SQL'}</button>
          <Sql run={run} step={selected ?? state.active} />
        </div>
        <p className="now" aria-live={playing ? 'off' : 'polite'}>{now}</p>
        {step && <Chosen run={run} step={step} state={state} onClose={() => setSelected(null)} />}
      </div>

      <div className="route">
        <Groups run={run} stops={stops.length} detail={detail} onChange={changeDetail} />
        <div className="map-box">
          <RouteMap run={run} state={state} wide={!phone} selected={selected} onSelect={(next) => setSelected(next === selected ? null : next)} />
        </div>
        <Pool run={run} state={state} />
      </div>

      <Outcome run={run} state={state} atEnd={stop === last} />

      <div className="memory">
        {indexes > 1 && <TreePath run={run} state={state} />}
        <FilePages run={run} state={state} />
      </div>

      <footer>
        <p>
          Every picture here is drawn from events that the engine recorded while it ran the query. The
          library is made up: its members, its loans and most of its books. Some science books are real
          titles by their real authors.
        </p>
        <p className="keys-help">Keys: space plays and pauses, the left and right arrows go one stop back or on.</p>
      </footer>

      <div className="player" role="group" aria-label="Player">
        <div className="buttons">
          <button type="button" onClick={() => go(stop - 1)} disabled={stop === 0}>Back</button>
          <button type="button" className="play" onClick={play}>{playing ? 'Pause' : 'Play'}</button>
          <button type="button" onClick={() => go(stop + 1)} disabled={stop === last}>Next</button>
        </div>
        <input
          type="range" min={0} max={last} value={stop} aria-label="Place in the recording"
          aria-valuetext={`Stop ${number(stop + 1)} of ${number(stops.length)}. ${now}`}
          style={{ '--done': `${(stop / last) * 100}%` } as React.CSSProperties}
          onChange={(event) => go(Number(event.target.value))}
        />
        <p className="place">Stop {number(stop + 1)} of {number(stops.length)}</p>
        <label>
          <span>Speed</span>
          <select value={speed} onChange={(event) => setSpeed(Number(event.target.value))}>
            {SPEEDS.map((each, i) => <option key={each.name} value={i}>{each.name}</option>)}
          </select>
        </label>
      </div>
    </main>
  )
}

/** Says how the events are grouped, and if the recording was cut. Nothing is shortened silently. */
function Groups({ run, stops, detail, onChange }: { run: Run; stops: number; detail: Detail; onChange: (detail: Detail) => void }) {
  const kept = run.events.length
  return (
    <div className="groups">
      <p>
        {kept < run.total
          ? <><strong>Cut short:</strong> this run had {number(run.total)} events, and only the first {number(kept)} were kept. They are shown in {plural(stops, 'stop')}.</>
          : kept === stops ? <>This run had {number(kept)} events. Each is a stop.</>
            : <>This run had {number(kept)} events. They are grouped into {plural(stops, 'stop')}.</>}
      </p>
      <label>
        <span>One stop is</span>
        <select value={detail} onChange={(event) => onChange(event.target.value as Detail)}>
          {DETAILS.map((each) => <option key={each.value} value={each.value}>{each.label}</option>)}
        </select>
      </label>
    </div>
  )
}

/** What the engine says about the chosen step. */
function Chosen({ run, step, state, onClose }: { run: Run; step: PlanStep; state: State; onClose: () => void }) {
  const way = run.events.find((event) => event.event === 'JoinChosen' && event.step === step.step)
  return (
    <section className="chosen" aria-labelledby="chosen-title">
      <h2 id="chosen-title">{title(step)}</h2>
      <p>The engine’s plan says: {step.label}.{way?.event === 'JoinChosen' && ` It uses this ${way.method} because ${way.why}.`}</p>
      <p>From the SQL: {step.parts.map((part, i) => <span key={part.start}>{i > 0 && ' and '}<code>{run.sql.slice(part.start, part.end).replace(/\s+/g, ' ')}</code></span>)}</p>
      <p>Asked for a row {plural(state.asked[step.step] ?? 0, 'time')}, gave {plural(state.given[step.step] ?? 0, 'row')}.</p>
      <button type="button" onClick={onClose}>Close</button>
    </section>
  )
}

function Outcome({ run, state, atEnd }: { run: Run; state: State; atEnd: boolean }) {
  const cut = atEnd && run.events.length < run.total
  const rows = cut ? run.rows : state.result
  return (
    <section className="result" aria-labelledby="result-title">
      <h2 id="result-title">{cut ? 'The recording ends here' : rows.length ? atEnd ? 'Result' : 'Result so far' : atEnd ? 'The result has no rows' : 'No rows yet'}</h2>
      {cut && <p>The engine went on. This is the result of the whole run.</p>}
      {rows.length > 0 ? (
        <table>
          <thead><tr>{run.columns.map((column) => <th key={column} scope="col">{column}</th>)}</tr></thead>
          <tbody>{rows.map((row, i) => <tr key={i}>{row.map((value, k) => <td key={k} className={/\s/.test(value) ? undefined : 'whole'}>{shown(value)}</td>)}</tr>)}</tbody>
        </table>
      ) : !atEnd && <p>{waiting(run, state)}</p>}
    </section>
  )
}
