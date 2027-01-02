// Serves the built site from out/ as GitHub Pages does: under /rowcast/, with nothing above it, and
// with gzip. Only for tests and measurements.
import { createReadStream, statSync } from 'node:fs'
import { createServer } from 'node:http'
import { extname, join, normalize, resolve } from 'node:path'
import { createGzip } from 'node:zlib'

const folder = resolve(import.meta.dirname, '../out')
const types: Record<string, string> = {
  '.html': 'text/html', '.js': 'text/javascript', '.css': 'text/css', '.json': 'application/json', '.woff2': 'font/woff2',
  '.wasm': 'application/wasm', '.png': 'image/png', '.svg': 'image/svg+xml',
}
const PLACE = '/rowcast'
const port = Number(process.argv[2] ?? 4173)

createServer((request, response) => {
  const path = decodeURIComponent(new URL(request.url ?? '/', 'http://localhost').pathname)
  if (path === PLACE) return response.writeHead(301, { location: `${PLACE}/` }).end()
  const inside = path.startsWith(`${PLACE}/`) ? path.slice(PLACE.length) : null
  const file = normalize(join(folder, inside?.endsWith('/') ? `${inside}index.html` : inside ?? 'nothing'))
  if (!file.startsWith(folder) || !statSync(file, { throwIfNoEntry: false })?.isFile()) {
    return response.writeHead(404).end('not found')
  }
  const type = types[extname(file)] ?? 'application/octet-stream'
  const small = !/woff2|png/.test(type) && /gzip/.test(String(request.headers['accept-encoding']))
  response.writeHead(200, { 'content-type': type, 'cache-control': 'max-age=600', ...(small && { 'content-encoding': 'gzip' }) })
  if (small) createReadStream(file).pipe(createGzip({ level: 6 })).pipe(response)
  else createReadStream(file).pipe(response)
}).listen(port, '127.0.0.1', () => console.log(`http://localhost:${port}${PLACE}/`))
