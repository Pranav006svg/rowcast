import runs from '../public/runs/index.json'
import { Playground } from '../components/Playground.tsx'

export default function Page() {
  return <Playground runs={runs} />
}
