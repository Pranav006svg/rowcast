// The parts of the page that show a run: all of them draw the same moment of the same player.

import type { CSSProperties } from 'react'
import { SPEEDS, type Player } from '../lib/player.ts'
import type { PlanStep, Run } from '../lib/run.ts'
import type { State } from '../lib/state.ts'
import { DETAILS, type Detail } from '../lib/stops.ts'
import { number, plural, shown, title, waiting } from '../lib/words.ts'
import { FilePages, Pool } from './Memory.tsx'
import { RouteMap } from './RouteMap.tsx'
import { TreePath } from './TreePath.tsx'

/** More rows, columns or letters than this would make the page slow. It says what it leaves out. */
const ROWS = 100
const COLUMNS = 40
const LETTERS = 200

export function Route({ player, phone }: { player: Player; phone: boolean }) {
  const { run, state, selected, select } = player
  return (
    <div className="route">
      <Groups player={player} />
      <div className="map-box">
        {run.plan.length > 0
          ? <RouteMap run={run} state={state} wide={!phone} selected={selected} onSelect={(next) => select(next === selected ? null : next)} />
          : <p className="no-route">This statement does not read rows from a table, so it has no route. Step through it to watch the pages that it changes.</p>}
      </div>
      <Pool run={run} state={state} />
    </div>
  )
}

/** Says how the events are grouped, and if the run was cut. Nothing is shortened silently. */
function Groups({ player: { run, stops, detail, hurries, changeDetail } }: { player: Player }) {
  const kept = run.events.length
  return (
    <div className="groups">
      <p>
        {kept < run.total
          ? <><strong>Cut short:</strong> this run had {number(run.total)} events{run.outcome === 'stopped' && ' until it was stopped'}, and only the first {number(kept)} were kept. They are shown in {plural(stops, 'stop')}.</>
          : kept === stops ? <>This run had {number(kept)} events. Each is a stop.</>
            : <>This run had {number(kept)} events. They are grouped into {plural(stops, 'stop')}.</>}
        {hurries && ' Play fast-forwards through long repeats.'}
      </p>
      <label>
        <span>One stop is</span>
        <select value={detail} onChange={(event) => changeDetail(event.target.value as Detail)}>
          {DETAILS.map((each) => <option key={each.value} value={each.value}>{each.label}</option>)}
        </select>
      </label>
    </div>
  )
}

/** What the engine says about the chosen step. */
export function Chosen({ run, step, state, onClose }: { run: Run; step: PlanStep; state: State; onClose: () => void }) {
  const way = run.events.find((event) => event.event === 'JoinChosen' && event.step === step.step)
  return (
    <section className="chosen" aria-labelledby="chosen-title">
      <h2 id="chosen-title">{title(step)}</h2>
      <p>The engine’s plan says: {cut(step.label)}.{way?.event === 'JoinChosen' && ` It uses this ${way.method} because ${way.why}.`}</p>
      <p>From the SQL: {step.parts.map((part, i) => <span key={i}>{i > 0 && ' and '}<code>{cut(run.sql.slice(part.start, part.end).replace(/\s+/g, ' '))}</code></span>)}</p>
      <p>Asked for a row {plural(state.asked[step.step] ?? 0, 'time')}, gave {plural(state.given[step.step] ?? 0, 'row')}.</p>
      <button type="button" onClick={onClose}>Close</button>
    </section>
  )
}

const cut = (text: string) => (text.length > LETTERS ? `${text.slice(0, LETTERS)}… (${number(text.length)} letters)` : text)

/** The result, as far as it is there. Names and values are text and never anything else. */
export function Outcome({ player: { run, state, stop, stops } }: { player: Player }) {
  const atEnd = stop === stops - 1
  const ended = atEnd && run.events.length < run.total
  const all = ended ? run.rows : run.outcome === 'changed' ? [] : state.result
  const count = ended || (atEnd && run.outcome === 'rows') ? run.rowCount : all.length
  const rows = all.slice(0, ROWS)
  const columns = run.columns.slice(0, COLUMNS)
  const heading = run.outcome === 'changed' ? (atEnd ? 'Done' : 'Not done yet')
    : run.outcome === 'stopped' ? (atEnd ? 'It was stopped after this' : rows.length ? 'Result so far' : 'No rows yet')
      : ended ? 'The recording ends here' : rows.length ? (atEnd ? 'Result' : 'Result so far') : atEnd ? 'The result has no rows' : 'No rows yet'
  return (
    <section id="result" className="result" aria-labelledby="result-title">
      <h2 id="result-title">{heading}</h2>
      {run.outcome === 'changed' && atEnd && <p>{run.message}</p>}
      {ended && run.outcome === 'rows' && <p>The engine went on. This is the result of the whole run.</p>}
      {count > rows.length && rows.length > 0 && <p>The first {number(rows.length)} of {number(count)} rows.</p>}
      {run.columns.length > COLUMNS && <p>The first {COLUMNS} of {number(run.columns.length)} columns.</p>}
      {rows.length > 0 ? (
        <div className="rows" role="region" aria-labelledby="result-title" tabIndex={0}>
          <table>
            {columns.length > 0 && <thead><tr>{columns.map((column, i) => <th key={i} scope="col">{cut(column)}</th>)}</tr></thead>}
            <tbody>{rows.map((row, i) => <tr key={i}>{row.slice(0, COLUMNS).map((value, k) => <td key={k} className={/\s/.test(value) || value.length > 24 ? undefined : 'whole'}>{cut(shown(value))}</td>)}</tr>)}</tbody>
          </table>
        </div>
      ) : !atEnd && run.outcome !== 'changed' && run.plan.length > 0 && <p>{waiting(run, state)}</p>}
    </section>
  )
}

export function MemoryParts({ player: { run, state } }: { player: Player }) {
  return (
    <div className="memory">
      {run.plan.filter((each) => each.kind === 'INDEX').length > 1 && <TreePath run={run} state={state} />}
      <FilePages run={run} state={state} />
    </div>
  )
}

export function Controls({ player }: { player: Player }) {
  const { now, stop, stops, playing, speed, forward, go, play, changeSpeed } = player
  const last = stops - 1
  return (
    <div className="player" role="group" aria-label="Player">
      {forward?.stretch && (
        <p className="forward" role="status">
          <strong>Fast-forward, {forward.times} times as fast.</strong> {number(forward.stretch.repeat.rows)} {forward.stretch.repeat.what} all go the same way.
        </p>
      )}
      <div className="buttons">
        <button type="button" onClick={() => go(stop - 1)} disabled={stop === 0}>Back</button>
        <button type="button" className="play" onClick={play} disabled={last === 0}>{playing ? 'Pause' : 'Play'}</button>
        <button type="button" onClick={() => go(stop + 1)} disabled={stop === last}>Next</button>
      </div>
      <input
        type="range" min={0} max={last} value={stop} aria-label="Place in the run"
        aria-valuetext={`Stop ${number(stop + 1)} of ${number(stops)}. ${now}`}
        style={{ '--done': `${last ? (stop / last) * 100 : 100}%` } as CSSProperties}
        onChange={(event) => go(Number(event.target.value))}
      />
      <p className="place">Stop {number(stop + 1)} of {number(stops)}</p>
      <label>
        <span>Speed</span>
        <select value={speed} onChange={(event) => changeSpeed(Number(event.target.value))}>
          {SPEEDS.map((each, i) => <option key={each.name} value={i}>{each.name}</option>)}
        </select>
      </label>
    </div>
  )
}
