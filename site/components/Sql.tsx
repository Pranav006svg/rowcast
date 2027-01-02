import { useMemo } from 'react'
import type { Run } from '../lib/run.ts'
import { marks, type Piece } from '../lib/sql.ts'
import { lineColor } from './color.ts'

/** SQL that ran. Names are underlined in the colour of their line, and the part of a step is marked. */
export function Sql({ run, step }: { run: Run; step: number | null }) {
  const draw = (piece: Piece, i: number) => {
    if (piece.table !== null) return <span key={i} className="of-table" style={{ borderColor: lineColor(run.plan, piece.table) }}>{piece.text}</span>
    return piece.keyword ? <b key={i}>{piece.text}</b> : <span key={i}>{piece.text}</span>
  }
  const pieces = useMemo(() => marks(run, step === null ? [] : [step]), [run, step])
  // Neighbours that are marked share one mark, so that its edge never covers a letter.
  const groups: Piece[][] = []
  for (const piece of pieces) {
    const group = groups.at(-1)
    if (group?.[0]?.active === piece.active) group.push(piece)
    else groups.push([piece])
  }
  return <>{groups.map((group, i) => (group[0]?.active ? <mark key={i}>{group.map(draw)}</mark> : <span key={i}>{group.map(draw)}</span>))}</>
}
