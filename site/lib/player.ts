'use client'

// Where the player is in a run. One number, the current stop, decides what every part of the page
// shows, so the SQL, the map, the result and the memory can never disagree.

import { useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react'
import { nextMove, repeats, stretches, type Move } from './forward.ts'
import type { Run } from './run.ts'
import { stateAt, type State } from './state.ts'
import { stopOf, stopsFor, usualDetail, type Detail } from './stops.ts'
import { story } from './words.ts'

export const SPEEDS = [{ name: 'Slow', stops: 2 }, { name: 'Medium', stops: 10 }, { name: 'Fast', stops: 50 }]

export interface Player {
  run: Run
  state: State
  now: string
  stop: number
  stops: number
  detail: Detail
  playing: boolean
  speed: number
  selected: number | null
  /** Whether Play has long repeats to run through at this speed. */
  hurries: boolean
  /** What Play is running through at this moment, if it is. */
  forward: Move | null
  go: (stop: number) => void
  play: () => void
  select: (step: number | null) => void
  changeDetail: (detail: Detail) => void
  changeSpeed: (speed: number) => void
}

const beginning = (run: Run | null, atEnd: boolean) => ({ run, stop: run && atEnd ? stopsFor(run, usualDetail(run)).length - 1 : 0, playing: false, selected: null as number | null, detail: run ? usualDetail(run) : 'row' as Detail })

/** Somebody who typed SQL wants its result, so then a run is shown from its end. */
export function usePlayer(run: Run | null, atEnd: boolean): Player | null {
  const [speed, changeSpeed] = useState(1)
  const [kept, setAt] = useState(() => beginning(run, atEnd))
  // Another run begins at its own start, and is never drawn with the place of the last one.
  const at = kept.run === run ? kept : beginning(run, atEnd)
  if (at !== kept) setAt(at)
  const { stop, playing, selected, detail } = at
  // Only for the run that it was meant for. The timer of a run that plays can fire once more after
  // the next run is there, and would take that one away from its result.
  const change = (part: Partial<typeof at>) => setAt((old) => (old.run === run ? { ...old, ...part } : old))

  const perSecond = SPEEDS[speed]?.stops ?? 1
  const stops = useMemo(() => (run ? stopsFor(run, detail) : [0]), [run, detail])
  const alike = useMemo(() => (run ? repeats(run) : []), [run])
  const fast = useMemo(() => stretches(alike, stops, perSecond), [alike, stops, perSecond])
  const last = stops.length - 1
  const from = (stops[stop - 1] ?? -1) + 1
  const to = stops[stop] ?? 0
  const state = useMemo(() => (run ? stateAt(run, to, from) : null), [run, to, from])
  const now = useMemo(() => (run ? story(run, from, to) : ''), [run, from, to])
  const move = nextMove(fast, stop, perSecond)

  useEffect(() => {
    if (!playing) return
    const timer = setTimeout(() => {
      const next = Math.min(last, move.to)
      change({ stop: next, playing: next < last })
    }, move.wait)
    return () => clearTimeout(timer)
  })

  const go = (stop: number) => change({ playing: false, stop: Math.max(0, Math.min(last, stop)) })
  const play = () => change(playing ? { playing: false } : { playing: last > 0, stop: stop === last ? 0 : stop })
  const select = (step: number | null) => change({ selected: step })

  // The keys work anywhere on the page, except where a control has its own use for them.
  const keys = useRef({ go, play, select, stop, there: run !== null })
  useLayoutEffect(() => { keys.current = { go, play, select, stop, there: run !== null } })
  // Before the page is painted, so that no key is lost once the map can be seen.
  useLayoutEffect(() => {
    const pressed = (event: KeyboardEvent) => {
      const { go, play, select, stop, there } = keys.current
      if (!there || event.ctrlKey || event.metaKey || event.altKey) return
      const target = event.target instanceof Element ? event.target : null
      if (event.key === 'Escape') return select(null)
      if (target?.closest('input, select, textarea')) return
      if (event.key === 'ArrowRight') go(stop + 1)
      else if (event.key === 'ArrowLeft') go(stop - 1)
      else if (event.key === ' ' && !target?.closest('button, a, summary, [role=button]')) play()
      else return
      event.preventDefault()
    }
    addEventListener('keydown', pressed)
    return () => removeEventListener('keydown', pressed)
  }, [])

  if (!run || !state) return null
  return {
    run, state, now, stop, stops: stops.length, detail, playing, speed, selected, hurries: fast.length > 0,
    forward: playing && move.stretch && move.times > 1 ? move : null,
    go, play, select, changeSpeed,
    changeDetail: (next) => change({ playing: false, detail: next, stop: stopOf(stopsFor(run, next), to) }), // Stays at the same event.
  }
}
