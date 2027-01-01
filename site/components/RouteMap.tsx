import type { CSSProperties, KeyboardEvent } from 'react'
import {
  firstShown, labelBox, layout, MOST_CHILDREN, pathOf, plateWidth, ROWS, short, sideways, SIGN,
  type Fan, type Point, type Station,
} from '../lib/layout.ts'
import type { Run } from '../lib/run.ts'
import type { State } from '../lib/state.ts'
import { countOf, number, shown, title } from '../lib/words.ts'
import { lineColor } from './color.ts'

interface Props {
  run: Run
  state: State
  wide: boolean
  selected: number | null
  onSelect: (step: number) => void
}

/** The root of the index that exactly one step searches, or undefined. */
function rootOf(run: Run) {
  const searching = run.plan.filter((step) => step.kind === 'INDEX')
  return searching.length === 1 ? run.nodes.find((node) => node.page === searching[0]?.tree) : undefined
}

export function RouteMap({ run, state, wide, selected, onSelect }: Props) {
  const root = rootOf(run)
  const map = layout(run.plan, run.sql, root?.children.length ?? 0, wide)
  const size = { '--map-width': `${map.width}px` } as CSSProperties

  return (
    <svg className="map" viewBox={`0 0 ${map.width} ${map.height}`} style={size} role="group" aria-label="Map of the query plan. Each stop on it is a step.">
      {map.zones.map((zone, i) => (
        <g key={zone.name}>
          <rect x={zone.from} width={zone.to - zone.from} height={map.height} fill={`var(--band${i % 2 ? '-next' : ''})`} />
          <text className="zone" x={zone.from + 18} y={map.height - 16}>{zone.name}</text>
        </g>
      ))}
      {map.fan && <Tree run={run} state={state} fan={map.fan} children={root?.children ?? []} />}
      {map.tracks.map((track) => track.lines.map((line, lane) => (
        <path
          key={`${track.step}-${line}`}
          className="track"
          d={pathOf(track.points, sideways(lane, track.lines.length, map.gap))}
          stroke={lineColor(run.plan, line)}
          strokeWidth={state.moved.has(track.step) ? map.gap : map.gap - 2.5}
        />
      )))}
      {map.lines.map((line) => {
        const width = plateWidth(line.name)
        return (
          <g key={line.step} className="plate">
            <rect x={line.plate.x - width / 2} y={line.plate.y - 12} width={width} height={24} rx={12} stroke={lineColor(run.plan, line.step)} />
            <text x={line.plate.x} y={line.plate.y + 5} textAnchor="middle">{short(line.name)}</text>
          </g>
        )
      })}
      {map.stations.map((station) => (
        <Stop key={station.step} run={run} state={state} station={station} selected={selected === station.step} onSelect={onSelect} />
      ))}
      <Sign run={run} state={state} stations={map.stations} />
    </svg>
  )
}

function Stop({ run, state, station, selected, onSelect }: { run: Run; state: State; station: Station; selected: boolean; onSelect: (step: number) => void }) {
  const step = run.plan[station.step]
  if (!step) return null
  const name = title(step)
  const count = countOf(run, state, step)
  const { x, y, anchor } = station.label
  const [width, height] = station.long === 'x' ? [station.length, 20] : [20, station.length]
  const text = labelBox(station, name, count)
  const press = (event: KeyboardEvent) => {
    if (event.key !== 'Enter' && event.key !== ' ') return
    event.preventDefault()
    onSelect(step.step)
  }
  return (
    <g className="station" role="button" tabIndex={0} aria-pressed={selected} aria-label={`${name} ${count}`} data-now={state.active === step.step || undefined} onClick={() => onSelect(step.step)} onKeyDown={press}>
      <rect className="area frame" x={text.x - 6} y={text.y - 2} width={text.width + 12} height={ROWS.name + ROWS.count + 8} rx={6} />
      <rect className="area" x={station.at.x - width / 2 - 8} y={station.at.y - height / 2 - 8} width={width + 16} height={height + 16} />
      <rect className="dot" x={station.at.x - width / 2} y={station.at.y - height / 2} width={width} height={height} rx={10} />
      <text className="name" x={x} y={y + 15} textAnchor={anchor}>{name}</text>{' '}
      <text className="count" x={x} y={y + 15 + ROWS.name} textAnchor={anchor}>{count}</text>
      {/* The layout keeps this row free. The engine makes no forecast yet, so nothing is shown. */}
      {step.forecast !== undefined && (
        <text className="count" x={x} y={y + 15 + ROWS.name + ROWS.count} textAnchor={anchor}>forecast {number(step.forecast)}</text>
      )}
    </g>
  )
}

/** Names the row that is on its way, at the step where it is. */
function Sign({ run, state, stations }: { run: Run; state: State; stations: Station[] }) {
  const station = stations.find((each) => each.step === state.active)
  const columns = run.tables.find((table) => table.name === run.plan[state.row?.step ?? -1]?.table)?.columns
  if (!station || !state.row || !columns) return null
  const full = `${columns[0]} ${shown(state.row.values[0] ?? '')}`
  const text = full.length > SIGN.letters ? `${full.slice(0, SIGN.letters - 1)}…` : full
  const { x, y } = station.sign
  return (
    <g className="sign">
      <rect x={x - SIGN.width / 2} y={y - SIGN.height / 2} width={SIGN.width} height={SIGN.height} rx={5} />
      <text x={x} y={y + 5} textAnchor="middle">{text}</text>
    </g>
  )
}

/** The index as a fan: its root, the pages below it, and the way of the last search. */
function Tree({ run, state, fan, children }: { run: Run; state: State; fan: Fan; children: number[] }) {
  const searched = state.search?.tree === run.plan[fan.step]?.tree ? state.search : null
  const visited = children.indexOf(searched?.pages[1] ?? -1)
  const first = firstShown(children.length, Math.max(0, visited))
  const color = lineColor(run.plan, fan.step)
  const across = fan.way === 'x'
  const curve = (from: Point, to: Point) => {
    const half = across ? { x: (from.x + to.x) / 2, y: 0 } : { x: 0, y: (from.y + to.y) / 2 }
    return across
      ? `M${from.x} ${from.y}C${half.x} ${from.y} ${half.x} ${to.y} ${to.x} ${to.y}`
      : `M${from.x} ${from.y}C${from.x} ${half.y} ${to.x} ${half.y} ${to.x} ${to.y}`
  }
  const ways = fan.children.length ? fan.children.map((child) => curve(fan.root, child) + curve(child, fan.end)) : [curve(fan.root, fan.end)]
  const taken = fan.children.length ? visited - first : searched ? 0 : -1
  const hidden = children.length - fan.children.length

  return (
    <g className="tree" role="img" aria-label={visited >= 0 ? `Index: root on page ${fan.step >= 0 ? run.plan[fan.step]?.tree : ''}, then page ${children[visited]}` : 'Index, not searched yet'}>
      {ways.map((d, i) => <path key={i} d={d} className="way" />)}
      {visited >= 0 || (searched && !children.length) ? <path d={ways[taken]} className="way taken" style={{ stroke: color }} /> : null}
      {fan.children.map((at, i) => {
        const on = i === taken
        const keys = run.nodes.find((node) => node.page === children[first + i])?.keys ?? []
        const from = shown(keys[0] ?? '').slice(0, 7)
        const to = shown(keys.at(-1) ?? '').slice(0, 7)
        return (
          <g key={i} className={on ? 'on' : undefined}>
            <circle cx={at.x} cy={at.y} r={on ? 8 : 5} stroke={on ? color : 'var(--edge)'} />
            <text className="keys" x={at.x} y={across ? at.y - 12 : at.y + 22} textAnchor="middle">{across ? `${from}–${to}` : `${from}+`}</text>
          </g>
        )
      })}
      <circle cx={fan.root.x} cy={fan.root.y} r={9} stroke={searched ? color : 'var(--edge)'} />
      {across ? (
        <>
          <text className="name" x={fan.root.x} y={fan.root.y + 32} textAnchor="middle">Index root</text>
          <text className="count" x={fan.root.x} y={fan.root.y + 50} textAnchor="middle">page {run.plan[fan.step]?.tree}</text>
          {hidden > 0 && <text className="count" x={fan.root.x} y={fan.root.y + 68} textAnchor="middle">{hidden} pages not shown</text>}
        </>
      ) : (
        <text className="count" x={fan.root.x - 16} y={fan.root.y + 5} textAnchor="end">Index root, page {run.plan[fan.step]?.tree}{hidden > 0 ? `, ${MOST_CHILDREN} of ${children.length} below` : ''}</text>
      )}
    </g>
  )
}
