import examples from '../public/runs/index.json'
import { Playground } from '../components/Playground.tsx'
import type { Example } from '../lib/run.ts'

export default function Page() {
  return <Playground examples={examples as [Example, ...Example[]]} />
}
