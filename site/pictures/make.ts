// Makes the pictures that stand outside the site, from the site itself, so they show nothing that
// it does not do:
//   app/opengraph-image.png   what LinkedIn and WhatsApp show for a link
//   frames/*.png              the recording in the README, one file for each picture
// Usage, after `pnpm build`: node pictures/make.ts <folder for the frames>
import { spawn } from 'node:child_process'
import { mkdirSync } from 'node:fs'
import { join } from 'node:path'
import { chromium } from '@playwright/test'

const site = spawn(process.execPath, [join(import.meta.dirname, '../test/serve.ts'), '4174'], { stdio: 'ignore' })
const browser = await chromium.launch()
try {
  await preview()
  const folder = process.argv[2]
  if (folder) await recording(folder)
} finally {
  await browser.close()
  site.kill()
}

async function open(width: number, height: number, example = '') {
  const page = await browser.newPage({ viewport: { width, height }, colorScheme: 'light' })
  for (let tries = 0; ; tries++) {
    try { await page.goto(`http://127.0.0.1:4174/rowcast/${example}`); break } catch (error) {
      if (tries === 20) throw error
      await new Promise((later) => setTimeout(later, 100))
    }
  }
  await page.locator('svg.map').waitFor()
  await page.evaluate(() => document.fonts.ready)
  return page
}

async function preview() {
  const page = await open(1440, 900, '?run=out-in-chennai')
  await page.getByRole('slider').press('End')
  await page.setViewportSize({ width: 1200, height: 630 })
  await page.evaluate(() => {
    const map = document.querySelector('svg.map')?.outerHTML ?? ''
    document.body.innerHTML = `
      <style>
        body { width: 1200px; height: 630px; overflow: hidden; background: #12303a; color: #fff; position: relative; }
        .words { display: block; position: absolute; left: 60px; top: 32px; padding: 0; }
        .words h1 { font-size: 36px; margin-bottom: 8px; }
        .words p { font-size: 54px; line-height: 1.1; font-weight: 800; letter-spacing: -0.02em; }
        .words small { display: block; font-size: 26px; color: #b4cbce; margin-top: 12px; }
        .card { position: absolute; left: 60px; top: 262px; width: 1140px; height: 368px; background: var(--band); border-radius: 18px 0 0 0; overflow: hidden; }
        .card svg { width: 1120px; min-width: 0; max-width: none; margin-top: 8px; }
      </style>
      <div class="words"><h1>Rowcast</h1><p>A SQL database I built<br>from scratch in Java</p><small>Type SQL and watch every row move. Pranav Kumar M P</small></div>
      <div class="card">${map}</div>`
  })
  await page.screenshot({ path: join(import.meta.dirname, '../app/opengraph-image.png') })
  await page.close()
}

/** Ten pictures a second of the page playing, as it plays, and then its result. */
async function recording(folder: string) {
  mkdirSync(folder, { recursive: true })
  const page = await open(1180, 760)
  let count = 0
  const shoot = async (times = 1) => {
    for (let i = 0; i < times; i++) await page.screenshot({ path: join(folder, `${String(count++).padStart(3, '0')}.png`) })
  }
  await shoot(6)
  const next = page.getByRole('button', { name: 'Next' })
  // One stop for each picture is the medium speed.
  for (let i = 0; i < 60; i++) { await next.click(); await page.mouse.move(600, 620); await shoot() }
  const last = Number(await page.getByRole('slider').getAttribute('max'))
  for (let at = 60; at < last; at += 24) { await page.getByRole('slider').fill(String(at)); await shoot() }
  await page.getByRole('slider').press('End')
  await page.evaluate(() => (document.activeElement as HTMLElement).blur())
  await shoot(4)
  await page.evaluate(() => document.querySelector('#result')?.scrollIntoView({ block: 'end' }))
  await page.evaluate(() => scrollBy(0, 110))
  await shoot(25)
}
