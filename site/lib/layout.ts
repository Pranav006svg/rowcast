// Lays out a plan as a route map. Input: the steps of a plan. Output: places, and nothing about how
// they look. Nothing here knows a query, so a plan that nobody has seen before gets a map too.
//
// The first table is the main line. Each join is a station on it where another table's line comes
// in, and from there on the lines run side by side, because a joined row carries the columns of
// both. After the joins come the other steps, in one row or around a corner.
//
// On a wide screen the main line runs to the right, and the other tables come in from above and
// below in turn. On a phone it runs down, and they come from the right.

import { leaves, parents, type PlanStep } from './run.ts'

export interface Point { x: number; y: number }
export interface Box { x: number; y: number; width: number; height: number }

export interface Station {
  step: number
  at: Point
  /** The station lies across its lines, so its long side is this way. */
  long: 'x' | 'y'
  length: number
  /** Top of the text, which has three rows: the name, the rows, and the forecast (see ROWS). */
  label: Point & { anchor: 'start' | 'middle' | 'end' }
  /** Where the sign of the row stands while the row is here. */
  sign: Point
}

/** The way from a step to the one above it, with the lines that run on it from side to side. */
export interface Track { step: number; points: Point[]; lines: number[] }

export interface Line { step: number; name: string; plate: Point }

/** The index that a lookup searches: a root, its children, and where they come together again. */
export interface Fan { step: number; root: Point; children: Point[]; end: Point; way: 'x' | 'y' }

/** A band behind the map. Each has rows made of one more table than the one before. */
export interface Zone { from: number; to: number; name: string }

export interface MapLayout {
  width: number
  height: number
  wide: boolean
  /** Distance between two lines that run side by side. */
  gap: number
  stations: Station[]
  tracks: Track[]
  lines: Line[]
  /** None on a phone. */
  zones: Zone[]
  /** Only if exactly one step searches an index, and there is room. */
  fan: Fan | null
}

/** Heights of the rows of a label. The third is kept free for the forecast, from Day 12 on. */
export const ROWS = { name: 18, count: 18, forecast: 18 }
export const LABEL_HEIGHT = ROWS.name + ROWS.count + ROWS.forecast
/** As many children of a tree node as there is room for. */
export const MOST_CHILDREN = 6

const LONGEST_NAME = 12
export const short = (name: string) => (name.length > LONGEST_NAME ? `${name.slice(0, LONGEST_NAME - 1)}…` : name)

/** Roughly, and rather too wide than too narrow. Good enough to keep things apart. */
export const textWidth = (text: string, size: number) => text.length * size * 0.56
export const plateWidth = (name: string) => textWidth(short(name), 14) + 18

const PAD = 24
const BESIDE = 100 // From the edge to the middle of a label that stands in the first column.

/** Children is how many the root of the searched index has, or 0. */
export function layout(plan: PlanStep[], sql: string, children: number, wide: boolean): MapLayout {
  const first = leaves(plan)[0]
  if (!first) throw new Error('a plan needs a step that reads a table')
  const above = parents(plan)

  // The main line: the first table and every step its rows go through.
  const spine: PlanStep[] = []
  for (let step: PlanStep | undefined = first; step; step = plan[above[step.step] ?? -1]) spine.push(step)
  const side = new Map<number, PlanStep>() // For each join, the step that reads its other table.
  for (const step of spine) {
    if (step.kind !== 'JOIN') continue
    const right = plan[step.below[1] ?? -1]
    if (!right || right.below.length) throw new Error('the right side of a join must be a table')
    side.set(step.step, right)
  }
  const searching = plan.filter((step) => step.kind === 'INDEX')
  const searched = searching.length === 1 ? searching[0] : undefined
  const joins = spine.filter((step) => step.kind === 'JOIN')
  const gap = joins.length < 3 ? 10 : 7
  const long = (lanes: number) => Math.max(20, lanes * gap + 12)

  // Two lines can read the same table, as in employees e JOIN employees boss. Then each gets the
  // words of the SQL as its name.
  const names = leaves(plan).map((leaf) => leaf.table)
  const name = (step: PlanStep) => {
    const part = step.parts[0]
    const twice = names.filter((other) => other === step.table).length > 1
    return twice && part ? sql.slice(part.start, part.end) : (step.table ?? '')
  }
  const fanSize = Math.min(children, MOST_CHILDREN)
  const parts = { spine, side, searched, fanSize, gap, long, name }
  return wide ? across(parts) : down(parts)
}

interface Parts {
  spine: PlanStep[]
  side: Map<number, PlanStep>
  searched: PlanStep | undefined
  fanSize: number
  gap: number
  long: (lanes: number) => number
  name: (step: PlanStep) => string
}

function across({ spine, side, searched, fanSize, gap, long, name }: Parts): MapLayout {
  const STEP = 150
  const FIRST = 182 // Longer, so that the name of the first table fits on its line.
  const LANE = 128
  const TREE = 200
  const WIDEST = 1000
  const LEAST_WIDTH = 960 // So that a small plan is not drawn huge.
  const joins = spine.filter((step) => side.has(step.step))
  const first = spine[0] as PlanStep
  const searchedJoin = joins.findIndex((join) => side.get(join.step) === searched)
  // Beside the first two joins there is room for the tree. Further right there are other lines.
  const inline = searched && (searched === first || (searchedJoin >= 0 && searchedJoin < 2)) ? searched : undefined
  const treeAbove = inline !== undefined && (inline === first || searchedJoin === 0)

  const fromAbove = joins.length ? LANE + 20 + LABEL_HEIGHT + PAD : 60 + LABEL_HEIGHT
  const upper = inline === first ? Math.max(152, fromAbove) : treeAbove ? TREE + 120 : fromAbove
  const y = upper
  const stations: Station[] = []
  const tracks: Track[] = []
  const lines: Line[] = []
  let fan: Fan | null = null
  let lanes: number[] = []
  let bottom = y + 30 + LABEL_HEIGHT
  let turns = false

  let x = inline === first ? 400 : BESIDE
  const labelAbove = (at: Point, half: number) => ({ x: at.x, y: at.y - half - 8 - LABEL_HEIGHT, anchor: 'middle' as const })
  const labelBelow = (at: Point, half: number) => ({ x: at.x, y: at.y + half + 8, anchor: 'middle' as const })

  const makeFan = (step: PlanStep, end: Point): Fan => ({
    step: step.step,
    way: 'x',
    root: { x: 74, y: end.y },
    children: Array.from({ length: fanSize }, (_, i) => ({ x: 250, y: end.y + (i - (fanSize - 1) / 2) * 34 })),
    end,
  })

  spine.forEach((step, i) => {
    const join = joins.indexOf(step)
    if (i === 0) {
      const at = { x, y }
      lanes = [step.step]
      stations.push({ step: step.step, at, long: 'y', length: 20, label: step === inline ? { x: x - 8, y: y + 18, anchor: 'start' } : labelBelow(at, 10), sign: { x, y: y - 36 } })
      if (step === inline) fan = makeFan(step, at)
      return
    }
    const before = { x, y }
    x += i === 1 ? FIRST + (first === inline ? 90 : 0) : STEP
    if (join >= 0) {
      const source = side.get(step.step) as PlanStep
      const up = join % 2 === 0
      const way = up ? -1 : 1
      const hasTree = source === inline
      const lane = hasTree ? TREE : LANE
      if (hasTree) x = Math.max(x, 400 + lane - 46 + 18)
      const at = { x, y }
      const from = hasTree ? { x: x - (lane - 46) - 18, y: y + way * lane } : { x: x - (LANE - 46) - 100, y: y + way * LANE }
      const bend = { x: x - (lane - 46), y: from.y }
      tracks.push({ step: source.step, points: [from, bend, { x, y: y + way * 46 }, at], lines: [source.step] })
      const middle = hasTree ? { x: (bend.x + x) / 2, y: (bend.y + y + way * 46) / 2 } : { x: from.x + 16 + plateWidth(name(source)) / 2, y: from.y }
      lines.push({ step: source.step, name: name(source), plate: middle })
      stations.push({
        step: source.step, at: from, long: 'y', length: 20,
        label: hasTree ? { x: from.x + 24, y: up ? from.y - 58 : from.y + 2, anchor: 'start' } : up ? labelAbove(from, 10) : labelBelow(from, 10),
        sign: hasTree || join === 0 ? { x: from.x, y: from.y + (hasTree && !up ? 72 : 36) } : { x: from.x - 62, y: from.y },
      })
      if (hasTree) fan = makeFan(source, from)
      bottom = Math.max(bottom, up ? 0 : from.y + (hasTree ? 130 : 20 + LABEL_HEIGHT))
      tracks.push({ step: spine[i - 1]?.step ?? 0, points: [before, at], lines: lanes })
      // From above it joins on top, and from below at the bottom, so no lines cross.
      lanes = up ? [source.step, ...lanes] : [...lanes, source.step]
      const half = long(lanes.length) / 2
      stations.push({
        step: step.step, at, long: 'y', length: half * 2,
        label: up ? labelBelow(at, half) : labelAbove(at, half),
        sign: { x, y: up ? y - half - 24 : y + half + 24 },
      })
      bottom = Math.max(bottom, y + half + 20 + LABEL_HEIGHT)
      return
    }
    // The rest stays in the row if all of it fits. If not, the line turns down after one station.
    const half = long(lanes.length) / 2
    const tail = spine.length - 1 - joins.length
    const place = i - joins.length - 1
    if (place === 0) turns = x + STEP * (tail - 1) > WIDEST
    const previous = spine[i - 1]?.step ?? 0
    if (!turns || place === 0) {
      const at = { x, y }
      tracks.push({ step: previous, points: [before, at], lines: lanes })
      stations.push({ step: step.step, at, long: 'y', length: half * 2, label: labelAbove(at, half), sign: { x, y: y + half + 24 } })
      return
    }
    x -= STEP
    // Below the text of the last join.
    const corner = { x: x + 90, y: y + Math.max(90, half + LABEL_HEIGHT + 40) }
    const at = { x: corner.x, y: corner.y + (place - 1) * 66 }
    const points = place === 1 ? [{ x, y }, { x: x + 26, y }, { x: corner.x, y: y + 64 }, at] : [{ x: corner.x, y: at.y - 66 }, at]
    tracks.push({ step: previous, points, lines: lanes })
    stations.push({
      step: step.step, at, long: 'x', length: half * 2,
      label: { x: at.x - half - 12, y: at.y - 20, anchor: 'end' }, sign: { x: at.x + half + 50, y: at.y },
    })
    bottom = Math.max(bottom, at.y + 20 + LABEL_HEIGHT - 20)
  })
  const firstStation = stations[0] as Station
  const second = stations.find((station) => station.step === spine[1]?.step)
  const start = firstStation.at
  // A plan of one step has no line, and its station already says which table it is.
  if (spine.length > 1) lines.unshift({ step: first.step, name: name(first), plate: { x: start.x + ((second?.at.x ?? start.x) - start.x) * 0.5, y } })
  if (treeAbove || inline === first) bottom = Math.max(bottom, y + (inline === first ? 130 : 0))

  const at = (step: PlanStep | undefined) => stations.find((station) => station.step === step?.step)?.at.x ?? 0
  const edges = joins.length ? [...joins.map((join) => at(join) - 75), at(joins.at(-1)) + 75] : spine.length > 1 ? [at(spine[1]) - 75] : []
  const names = joins.length ? [...joins.map((_, i) => `${i + 1} table${i ? 's' : ''}`), `${joins.length + 1} tables`, 'Finish'] : spine.length > 1 ? ['Read', 'Finish'] : ['Read']
  const right = Math.max(...stations.map((station) => (station.long === 'x' ? station.sign.x + 46 : station.at.x + 70)))
  const width = Math.max(LEAST_WIDTH, right + PAD)
  const zones = names.map((name, i) => ({ name, from: edges[i - 1] ?? 0, to: edges[i] ?? width }))
  return { width, height: bottom + PAD + 30, wide: true, gap, stations, tracks, lines, zones, fan }
}

function down({ spine, side, searched, fanSize, gap, long, name }: Parts): MapLayout {
  const WIDTH = 360
  const X = 48
  const RIGHT = 318
  const STEP = 78
  const JOIN = 164
  const TREE = 320
  const first = spine[0] as PlanStep
  const stations: Station[] = []
  const tracks: Track[] = []
  const lines: Line[] = []
  let fan: Fan | null = null
  let lanes: number[] = [first.step]
  const text = (y: number, half: number) => ({ x: X + half + 12, y: y - 18, anchor: 'start' as const })

  let y = first === searched ? 222 : 26
  stations.push({ step: first.step, at: { x: X, y }, long: 'x', length: 20, label: text(y, 22), sign: { x: WIDTH - 46, y } })
  const makeFan = (step: PlanStep, root: Point, end: Point): Fan => ({
    step: step.step, way: 'y', root, end,
    children: Array.from({ length: fanSize }, (_, i) => ({ x: 213 + (i - (fanSize - 1) / 2) * 48, y: root.y + 60 })),
  })
  if (first === searched) fan = makeFan(first, { x: 190, y: 20 }, { x: X, y })

  spine.slice(1).forEach((step, i) => {
    const before = { x: X, y }
    const previous = spine[i]
    const source = side.get(step.step)
    if (!source) {
      // More room under the first station for the name of the line, and under a join for its text.
      y += i === 0 || side.has(previous?.step ?? -1) ? 108 : STEP
      const half = long(lanes.length) / 2
      tracks.push({ step: previous?.step ?? 0, points: [before, { x: X, y }], lines: lanes })
      stations.push({ step: step.step, at: { x: X, y }, long: 'x', length: half * 2, label: text(y, Math.max(half, 22)), sign: { x: WIDTH - 46, y } })
      return
    }
    const hasTree = source === searched
    y += hasTree ? TREE : JOIN
    const from = { x: RIGHT, y: y - (hasTree ? 84 : 78) }
    const at = { x: X, y }
    tracks.push({ step: source.step, points: [from, { x: from.x, y: y - 36 }, { x: from.x - 36, y }, at], lines: [source.step] })
    lines.push({ step: source.step, name: name(source), plate: { x: 196, y } })
    stations.push({
      step: source.step, at: from, long: 'x', length: 20,
      label: { x: from.x - 18, y: from.y - 14, anchor: 'end' },
      sign: { x: WIDTH - 46, y: from.y - 31 },
    })
    if (hasTree) fan = makeFan(source, { x: 213, y: from.y - 142 }, from)
    tracks.push({ step: previous?.step ?? 0, points: [before, at], lines: lanes })
    lanes = [source.step, ...lanes] // It comes from the right, and stays on the right.
    const half = long(lanes.length) / 2
    stations.push({
      step: step.step, at, long: 'x', length: half * 2,
      label: { x: X + Math.max(half, 22) + 12, y: y + 14, anchor: 'start' }, sign: { x: WIDTH - 46, y },
    })
  })
  const start = stations[0] as Station
  const plateX = Math.max(X, plateWidth(name(first)) / 2 + 2)
  if (spine.length > 1) lines.unshift({ step: first.step, name: name(first), plate: { x: plateX, y: start.at.y + 58 } })
  return { width: WIDTH, height: y + LABEL_HEIGHT + PAD, wide: false, gap, stations, tracks, lines, zones: [], fan }
}

/** The sign on the map that names the row on its way. Longer names are cut. */
export const SIGN = { width: 82, height: 26, letters: 10 }

/** The box around the text of a station, for a name and a count of this length. */
export function labelBox(station: Station, name: string, count: string): Box {
  const width = Math.max(textWidth(name, 17), textWidth(count, 14.5))
  const { x, y, anchor } = station.label
  return { x: anchor === 'start' ? x : anchor === 'end' ? x - width : x - width / 2, y, width, height: LABEL_HEIGHT }
}

/** The way as an SVG path, moved sideways by d, with round corners. */
export function pathOf(points: Point[], d = 0, radius = 16): string {
  const unit = (a: Point, b: Point): Point => {
    const length = Math.hypot(b.x - a.x, b.y - a.y) || 1
    return { x: (b.x - a.x) / length, y: (b.y - a.y) / length }
  }
  const moved = points.map((p, i) => {
    const u = unit(points[Math.max(0, i - 1)] ?? p, points[Math.max(1, i)] ?? p)
    const v = i > 0 && i < points.length - 1 ? unit(p, points[i + 1] ?? p) : u
    const n = { x: -(u.y + v.y), y: u.x + v.x }
    const k = d / (n.x * -u.y + n.y * u.x || 1)
    return { x: p.x + n.x * k, y: p.y + n.y * k }
  })
  const text = (p: Point) => `${round(p.x)} ${round(p.y)}`
  return moved.map((p, i) => {
    if (i === 0) return `M${text(p)}`
    const next = moved[i + 1]
    const last = moved[i - 1]
    if (!next || !last) return `L${text(p)}`
    const r = Math.min(radius, Math.hypot(p.x - last.x, p.y - last.y) / 2, Math.hypot(next.x - p.x, next.y - p.y) / 2)
    const a = unit(p, last)
    const b = unit(p, next)
    return `L${text({ x: p.x + a.x * r, y: p.y + a.y * r })}Q${text(p)} ${text({ x: p.x + b.x * r, y: p.y + b.y * r })}`
  }).join('')
}
const round = (n: number) => Math.round(n * 10) / 10

/** How far a line is from the middle of its track. */
export const sideways = (lane: number, lanes: number, gap: number) => (lane - (lanes - 1) / 2) * gap

/**
 * Which children of a node to show if there are too many: a window with the one that was visited.
 * Gives the place of the first one.
 */
export function firstShown(children: number, visited: number): number {
  return Math.max(0, Math.min(visited - Math.floor(MOST_CHILDREN / 2), children - MOST_CHILDREN))
}
