import type { NextConfig } from 'next'

// A folder of plain files. There is no server, so the site can be hosted anywhere.
const config: NextConfig = {
  output: 'export',
  devIndicators: false,
  // Otherwise `next dev` writes a file of its own into the folder of everyone who tries the site.
  agentRules: false,
  experimental: { agentUpgrade: false },
  turbopack: { root: import.meta.dirname },
}
export default config
