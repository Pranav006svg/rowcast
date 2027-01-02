import { createHash } from 'node:crypto'
import { existsSync, readFileSync } from 'node:fs'
import type { NextConfig } from 'next'

const engine = ['engine/engine.wasm', 'engine/engine.wasm-runtime.js', 'worker.js'].map((name) => new URL(`public/${name}`, import.meta.url))
if (!engine.every((file) => existsSync(file))) {
  throw new Error('The engine is missing. Make it in the folder above with: ./gradlew :browser:forSite')
}
const version = createHash('sha256')
for (const file of engine) version.update(readFileSync(file))

// A folder of plain files. There is no server, so the site can be hosted anywhere.
const config: NextConfig = {
  output: 'export',
  // GitHub Pages serves it at pranav006svg.github.io/rowcast/. The same here and there, so that a
  // wrong address is found at home.
  basePath: '/rowcast',
  env: { BASE_PATH: '/rowcast', ENGINE_VERSION: version.digest('hex').slice(0, 12) },
  devIndicators: false,
  // Otherwise `next dev` writes a file of its own into the folder of everyone who tries the site.
  agentRules: false,
  experimental: { agentUpgrade: false },
  turbopack: { root: import.meta.dirname },
}
export default config
