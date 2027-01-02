// Measures what a visitor waits for: how much is downloaded, when the first query is on the map, and
// how long their own query takes. A proxy between the browser and the site makes the connection
// slow, because the browser's own setting does not reach the worker that loads the engine.
// Usage, after `pnpm build`: node test/measure.ts [times]
import { spawn } from 'node:child_process'
import { createServer, connect, type Socket } from 'node:net'
import { chromium, firefox, webkit, type BrowserType } from '@playwright/test'

const TIMES = Number(process.argv[2] ?? 9)
const SITE = 4175
const PROXY = 4176
const LINES = [
  { name: 'No limit', megabits: Infinity, trip: 0 },
  { name: 'Normal mobile, 9 Mbit/s and 60 ms', megabits: 9, trip: 60 },
  { name: 'Slow mobile, 1.6 Mbit/s and 150 ms', megabits: 1.6, trip: 150 },
]

let line = LINES[0] as (typeof LINES)[number]
let received = 0
let free = 0 // When the line has sent everything that was given to it.
function pass(from: Socket, to: Socket, down: boolean) {
  let order = Promise.resolve()
  const later = (action: () => void, at: number) => {
    order = order.then(async () => {
      const wait = at - performance.now()
      if (wait > 0) await new Promise((done) => setTimeout(done, wait))
      action()
    })
  }
  from.on('data', (data) => {
    let sent = performance.now()
    if (down) {
      received += data.length
      free = Math.max(free, sent) + (data.length * 8) / (line.megabits * 1000)
      sent = free
    }
    later(() => { if (!to.destroyed) to.write(data) }, sent + line.trip / 2)
  })
  from.on('end', () => later(() => to.end(), performance.now() + line.trip / 2))
  from.on('error', () => to.destroy())
  from.on('close', () => later(() => to.end(), performance.now()))
}
const proxy = createServer((browser) => {
  // A new connection takes one trip, and its encryption another one.
  browser.pause()
  setTimeout(() => {
    const site = connect(SITE, '127.0.0.1')
    pass(browser, site, false)
    pass(site, browser, true)
    browser.resume()
  }, line.trip * 2)
}).listen(PROXY, '127.0.0.1')
const site = spawn(process.execPath, [new URL('serve.ts', import.meta.url).pathname.replace(/^\/(\w:)/, '$1').replaceAll('%20', ' '), String(SITE)], { stdio: 'ignore' })
await new Promise((ready) => setTimeout(ready, 700))

const middle = (values: number[]) => values.toSorted((a, b) => a - b)[Math.floor(values.length / 2)] ?? NaN
const range = (values: number[]) => `${Math.round(middle(values))} (${Math.round(Math.min(...values))} to ${Math.round(Math.max(...values))})`

async function visits(type: BrowserType, label: string) {
  const browser = await type.launch()
  for (line of LINES) {
    const words: number[] = [], first: number[] = [], own: number[] = [], again: number[] = [], size: number[] = []
    for (let i = 0; i < TIMES; i++) {
      const context = await browser.newContext({ viewport: { width: 390, height: 664 } })
      const page = await context.newPage()
      await page.addInitScript(() => {
        const seen = window as unknown as { words?: number; map?: number }
        new MutationObserver(() => {
          if (document.querySelector('header')) seen.words ??= performance.now()
          if (document.querySelector('svg.map')) seen.map ??= performance.now()
        }).observe(document, { childList: true, subtree: true })
      })
      const visit = async () => {
        received = 0
        await page.goto(`http://127.0.0.1:${PROXY}/rowcast/`)
        await page.locator('svg.map').waitFor({ timeout: 120_000 })
        return page.evaluate(() => {
          const seen = window as unknown as { words: number; map: number }
          return { words: seen.words, map: seen.map }
        })
      }
      const seen = await visit()
      await page.waitForLoadState('networkidle')
      size.push(received / 1000)
      words.push(seen.words)
      first.push(seen.map)
      await page.getByRole('button', { name: 'Write SQL' }).click()
      await page.getByLabel('Your SQL').fill("SELECT b.topic, COUNT(*) FROM loans l JOIN books b ON b.code = l.book GROUP BY b.topic")
      own.push(await page.evaluate(() => new Promise<number>((told) => {
        const from = performance.now()
        new MutationObserver((_, watch) => {
          if (!document.querySelector('.result td')) return
          watch.disconnect()
          told(performance.now() - from)
        }).observe(document, { childList: true, subtree: true })
        document.querySelector<HTMLElement>('.run')?.click()
      })))
      again.push((await visit()).map)
      await context.close()
    }
    console.log(`| ${label} | ${line.name} | ${Math.round(middle(size))} kB | ${range(words)} | ${range(first)} | ${range(again)} | ${range(own)} |`)
  }
  await browser.close()
}

const SLOW = 'SELECT COUNT(*) FROM members a JOIN members b ON a.id < b.id JOIN members c ON b.id < c.id'

/** How long the page stands still while the engine is busy, and how soon it is ready after Stop. */
async function busy(type: BrowserType, label: string) {
  line = LINES[0] as (typeof LINES)[number]
  const browser = await type.launch()
  const pause: number[] = [], limit: number[] = [], stopped: number[] = [], ready: number[] = []
  for (let i = 0; i < TIMES; i++) {
    const page = await browser.newPage({ viewport: { width: 1440, height: 900 } })
    await page.goto(`http://127.0.0.1:${PROXY}/rowcast/`)
    await page.locator('svg.map').waitFor()
    await page.getByLabel('Your SQL').fill(SLOW)
    const seen = await page.evaluate(async () => {
      const button = (name: string) => [...document.querySelectorAll('button')].find((each) => each.textContent?.trim() === name)
      const until = (true_: () => unknown) => new Promise<number>((told) => {
        const look = () => (true_() ? told(performance.now()) : setTimeout(look, 1))
        look()
      })
      const problem = () => document.querySelector('.problem')?.textContent ?? ''
      let pause = 0
      let last = performance.now()
      const watch = setInterval(() => { const now = performance.now(); pause = Math.max(pause, now - last); last = now }, 1)
      let from = performance.now()
      button('Run')?.click()
      await until(() => !problem().includes('Stopped') && button('Stop')?.disabled === false)
      const limit = await until(() => problem().includes('too long')) - from
      clearInterval(watch)
      button('Run')?.click()
      await until(() => !problem() && button('Stop')?.disabled === false)
      await new Promise((later) => setTimeout(later, 1_000))
      from = performance.now()
      button('Stop')?.click()
      const stopped = await until(() => problem().includes('Stopped')) - from
      const ready = await until(() => button('Run')?.disabled === false) - from
      return { pause, limit, stopped, ready }
    })
    pause.push(seen.pause)
    limit.push(seen.limit)
    stopped.push(seen.stopped)
    ready.push(seen.ready)
    await page.close()
  }
  await browser.close()
  console.log(`| ${label} | ${range(limit)} | ${range(pause)} | ${range(stopped)} | ${range(ready)} |`)
}

console.log(`Milliseconds, the middle of ${TIMES} visits and the range.\n`)
console.log('| Browser | Connection | Downloaded | First words | First query on the map | The same on a second visit | Own query, from Run to its rows |')
console.log('|---|---|---|---|---|---|---|')
await visits(chromium, 'Chromium')
await visits(firefox, 'Firefox')
await visits(webkit, 'WebKit')
console.log('\n| Browser | A query far too slow for the limit was stopped after | Longest time the page stood still meanwhile | Stop shown | Run can be pressed again |')
console.log('|---|---|---|---|---|')
await busy(chromium, 'Chromium')
await busy(firefox, 'Firefox')
await busy(webkit, 'WebKit')
proxy.close()
site.kill()
process.exit(0)
