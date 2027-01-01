import type { NextConfig } from 'next'

// A folder of plain files. There is no server, so the site can be hosted anywhere.
const config: NextConfig = {
  output: 'export',
  devIndicators: false,
  turbopack: { root: import.meta.dirname },
}
export default config
