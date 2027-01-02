// A visitor types SQL, and the real engine runs it in a worker.
import AxeBuilder from '@axe-core/playwright'
import { expect, test, type Page } from '@playwright/test'

const field = (page: Page) => page.getByLabel('Your SQL')
const button = (page: Page, name: string) => page.getByRole('button', { name, exact: true })
const problem = (page: Page) => page.locator('.problem')
const rows = (page: Page) => page.locator('.result tbody tr')

const SLOW = 'SELECT COUNT(*)\nFROM members a\nJOIN members b ON a.id < b.id\nJOIN members c ON b.id < c.id'

async function start(page: Page) {
  await page.goto('')
  await expect(page.locator('svg.map')).toBeVisible()
}
async function run(page: Page, sql: string) {
  await field(page).fill(sql)
  await button(page, 'Run').click()
}
/** Checks that the page goes on while something else is busy. */
async function longestPause(page: Page, during: () => Promise<void>): Promise<number> {
  await page.evaluate(() => {
    const at = window as unknown as { pause: number; last: number }
    at.pause = 0
    at.last = performance.now()
    setInterval(() => {
      const now = performance.now()
      at.pause = Math.max(at.pause, now - at.last)
      at.last = now
    }, 10)
  })
  await during()
  return page.evaluate(() => (window as unknown as { pause: number }).pause)
}

test('the page says what it is, who made it and where the code is', async ({ page }) => {
  await start(page)
  await expect(page.locator('header')).toContainText('A SQL database I built from scratch in Java')
  await expect(page.locator('header')).toContainText('Pranav Kumar M P')
  await expect(page.getByRole('link', { name: 'GitHub' })).toHaveAttribute('href', 'https://github.com/Pranav006svg/rowcast')
  await expect(page).toHaveTitle(/SQL database.*Java/)
})

test('own SQL runs, and its result is there at once', async ({ page }) => {
  await start(page)
  await run(page, 'select name from members where id = 788')
  await expect(page.getByRole('heading', { name: 'Your own SQL' })).toBeVisible()
  await expect(rows(page)).toHaveText(['Latha Nair'])
  await expect(page.getByRole('link', { name: 'See the result: 1 row' })).toBeVisible()
  await expect(page.locator('.station')).toHaveText([/Look up members/, /Pick columns/])
  // Play shows how it came about, from the start.
  await button(page, 'Play').click()
  await expect(button(page, 'Pause')).toBeVisible()
  await expect(page.locator('.place')).toHaveText(/^Stop [1-9] of/)
  await field(page).press('End')
  await field(page).pressSequentially(' or id = 2')
  await field(page).press('Control+Enter')
  await expect(rows(page)).toHaveCount(2)
})

test('a run that still plays does not move the next one away from its result', async ({ page }) => {
  await start(page)
  await page.getByLabel('Speed').selectOption('Fast')
  for (let i = 1; i <= 12; i++) {
    await run(page, `SELECT name FROM members WHERE id = ${i} OR id = 1200`)
    await expect(rows(page)).toHaveCount(2)
    const [, at, last] = await page.locator('.place').innerText().then((text) => /Stop ([\d,]+) of ([\d,]+)/.exec(text) ?? [])
    expect(at, `query ${i}`).toBe(last)
    await expect(button(page, 'Play')).toBeVisible()
    await button(page, 'Play').click()
    await expect(page.locator('.place')).not.toHaveText(`Stop ${last} of ${last}`)
  }
})

test('a mistake is marked where it is, in plain words', async ({ page }) => {
  await start(page)
  await run(page, 'SELECT name\nFORM members')
  await expect(problem(page)).toContainText('Line 2, column 1. Did you mean FROM?')
  await expect(page.locator('.wrong')).toHaveText('FORM')
  await expect(field(page)).toHaveAttribute('aria-invalid', 'true')
  await expect(page.locator('svg.map')).toHaveCount(0)
  const { violations } = await new AxeBuilder({ page }).analyze()
  expect(violations.map((each) => each.id)).toEqual([])
  // Typing takes the mark away, as it may stand in a wrong place now.
  await field(page).pressSequentially(' ')
  await expect(page.locator('.wrong')).toHaveCount(0)
  await run(page, 'SELECT name FROM')
  await expect(problem(page)).toContainText('Line 1, column 17')
  await expect(page.locator('.wrong')).toHaveText(' ')
})

test('SQL, names and data are text and never HTML', async ({ page }) => {
  await start(page)
  await page.evaluate(() => { (window as unknown as { hacked: number }).hacked = 0 })
  const evil = '<img src=x onerror=hacked=1><b>x</b><script>hacked=1</script>'
  await run(page, `CREATE TABLE "${evil.slice(0, 28)}" ("<b>bold</b>" TEXT)`)
  await expect(page.locator('.result')).toContainText(`Made table ${evil.slice(0, 28)}.`)
  await run(page, `INSERT INTO "${evil.slice(0, 28)}" VALUES ('${evil}')`)
  await expect(page.locator('.result')).toContainText('1 row added.')
  await run(page, `SELECT "<b>bold</b>" FROM "${evil.slice(0, 28)}" WHERE "<b>bold</b>" <> '<i>no</i>'`)
  await expect(rows(page)).toHaveText([evil])
  await expect(page.locator('.result th')).toHaveText('<b>bold</b>')
  await page.locator('.station').first().click()
  await run(page, `SELECT ${evil}`)
  await expect(problem(page)).toBeVisible()
  await run(page, `SELECT '${evil}' + 1 FROM cities`)
  await expect(problem(page)).toContainText('<img')
  await page.getByText('Tables you can use').click()
  await expect(page.locator('.tables')).toContainText('<b>bold</b>')
  expect(await page.evaluate(() => (window as unknown as { hacked: number }).hacked)).toBe(0)
  expect(await page.locator('main img, main i, main script, .result b, .tables b').count()).toBe(0)
})

test('a slow query is stopped after 5 seconds, and the page never waits for it', async ({ page }) => {
  await start(page)
  await run(page, "UPDATE members SET name = 'Changed before' WHERE id = 1")
  await expect(page.locator('.result')).toContainText('1 row changed.')
  const pause = await longestPause(page, async () => {
    await run(page, SLOW)
    await expect(button(page, 'Stop')).toBeEnabled()
    // The answer to the statement before is not shown as if it were the answer to this one.
    await expect(page.getByText('Running… Press Stop to end it.')).toBeVisible()
    await expect(page.locator('.result')).toHaveCount(0)
    await expect(page.locator('svg.map')).toHaveCount(0)
    await expect(problem(page)).toContainText('Stopped, because it took too long. A statement may run for 5 seconds here. Nothing was changed.', { timeout: 15_000 })
  })
  expect(pause).toBeLessThan(1_000) // A test machine is busy. The measurements say more.
  await expect(page.locator('.groups')).toContainText('until it was stopped')
  await expect(page.locator('svg.map')).toBeVisible() // What it did so far can be watched.
  await run(page, 'SELECT name FROM members WHERE id = 1')
  await expect(rows(page)).toHaveText(['Changed before'])
})

test('an answer that comes just when the page says "Running" is still shown', async ({ page }) => {
  // The worker answers after 300 milliseconds, which is when the old map goes.
  let wait = 290
  await page.route('**/worker.js*', async (route) => {
    const answer = await route.fetch()
    const late = `const send = postMessage.bind(self); self.postMessage = (told, ...rest) => setTimeout(() => send(told, ...rest), 'text' in told ? ${wait} : 0)`
    await route.fulfill({ response: answer, body: `${late}\n${await answer.text()}` })
  })
  for (; wait <= 306; wait += 4) {
    await start(page)
    await run(page, 'SELECT name FROM cities')
    await expect(rows(page)).toHaveCount(3)
  }
})

test('Stop works while the engine is busy, and keeps what was changed before', async ({ page }) => {
  await start(page)
  await run(page, "INSERT INTO cities VALUES (9, 'Pune')")
  await expect(page.locator('.result')).toContainText('1 row added.')
  await run(page, SLOW)
  await button(page, 'Stop').click()
  await expect(problem(page)).toContainText('Stopped. Nothing was changed.')
  // The old message goes while the next statement runs, or that one would look stopped too.
  await run(page, SLOW)
  await expect(button(page, 'Stop')).toBeEnabled()
  await expect(problem(page)).toHaveCount(0)
  await button(page, 'Stop').click()
  await expect(problem(page)).toContainText('Stopped. Nothing was changed.')
  await run(page, 'SELECT name FROM cities WHERE id = 9')
  await expect(rows(page)).toHaveText(['Pune'])
})

test('a statement that holds too many rows says so', async ({ page }) => {
  await start(page)
  await run(page, 'SELECT a.id FROM members a JOIN members b ON a.id <> b.id')
  await expect(problem(page)).toContainText('A statement may hold 50,000 rows here')
  await run(page, `SELECT name FROM members -- ${'x'.repeat(5_000)}`)
  await expect(problem(page)).toContainText('A statement may have 5,000 characters here')
})

test('Reset brings the library back and keeps the SQL', async ({ page }) => {
  await start(page)
  await run(page, 'DELETE FROM members')
  await expect(page.locator('.result')).toContainText('1200 rows deleted.')
  await run(page, 'SELECT COUNT(*) FROM members')
  await expect(rows(page)).toHaveText(['0'])
  await button(page, 'Reset').click()
  await expect(page.getByRole('status')).toContainText('You have a fresh library.')
  await expect(field(page)).toHaveValue('SELECT COUNT(*) FROM members')
  await button(page, 'Run').click()
  await expect(rows(page)).toHaveText(['1200'])
})

test('two visitors do not see each other', async ({ page, context }) => {
  await start(page)
  await run(page, 'DELETE FROM cities')
  await expect(page.locator('.result')).toContainText('3 rows deleted.')
  const other = await context.newPage()
  await start(other)
  await run(other, 'SELECT name FROM cities')
  await expect(rows(other)).toHaveCount(3)
})

test('a long result shows its first 100 rows and says how many there are', async ({ page }) => {
  await start(page)
  await run(page, 'SELECT id, name FROM members')
  await expect(rows(page)).toHaveCount(100)
  await expect(page.locator('.result')).toContainText('The first 100 of 1,200 rows.')
})

test('Play fast-forwards through the 1,200 members, and says so', async ({ page }) => {
  await page.goto('?run=out-in-chennai')
  await expect(page.locator('.groups')).toContainText('Play fast-forwards through long repeats.')
  await button(page, 'Play').click()
  await expect(page.locator('.forward')).toContainText(/Fast-forward, \d+ times as fast. 1,200 rows of members all go the same way./)
  // All of them are counted, and the usual speed comes back before the last ones.
  await expect(page.locator('.forward')).toHaveCount(0, { timeout: 10_000 })
  await expect(page.locator('.station', { hasText: 'Read members' })).toContainText(/1,(19\d|200) rows/)
})

test('a visible letter stands exactly where its typed one is', async ({ page }) => {
  for (const width of [1440, 390]) {
    await page.setViewportSize({ width, height: 800 })
    await start(page)
    if (width < 700) await button(page, 'Write SQL').click()
    for (const sql of ['SELECT name\n\n  FROM members\n', 'SELECT name, joined, id FROM members WHERE name = \'a long line that has to be broken\' AND id > 7', 'x'.repeat(300), '\tதமிழ் 🚀 SELECT', '']) {
      await field(page).fill(sql)
      const box = await page.evaluate(() => {
        const [front, back] = ['.editor textarea', '.editor pre'].map((each) => document.querySelector(each) as HTMLElement)
        if (!front || !back) throw new Error('no editor')
        const style = (each: HTMLElement) => { const s = getComputedStyle(each); return [s.font, s.letterSpacing, s.padding, s.whiteSpace, s.overflowWrap, s.tabSize, s.width].join() }
        return { front: front.scrollHeight, back: back.clientHeight, same: style(front) === style(back) }
      })
      expect(box.same).toBe(true)
      expect(box.front, sql).toBeLessThanOrEqual(box.back)
    }
  }
})

test('if the engine does not arrive, a recording plays, and it can be tried again', async ({ page }) => {
  await page.route('**/engine.wasm*', (route) => route.abort())
  await page.goto('')
  await expect(page.getByText('This is a recording.')).toBeVisible()
  await expect(page.getByText('The database did not load')).toBeVisible()
  await expect(page.locator('svg.map')).toBeVisible()
  await page.unroute('**/engine.wasm*')
  await button(page, 'Try again').click()
  await expect(page.getByText('Live in your browser')).toBeVisible()
  await run(page, 'SELECT name FROM cities')
  await expect(rows(page)).toHaveCount(3)
})

test('a browser that is too old for this WebAssembly gets a recording', async ({ page }) => {
  await page.route('**/worker.js*', async (route) => {
    const answer = await route.fetch()
    const old = "WebAssembly.compileStreaming = async () => { throw new WebAssembly.CompileError('unknown type') }"
    await route.fulfill({ response: answer, body: `${old}\n${await answer.text()}` })
  })
  await page.goto('')
  await expect(page.getByText('this browser cannot run it')).toBeVisible()
  await expect(page.locator('svg.map')).toBeVisible()
})

test('an engine that breaks is started again', async ({ page }) => {
  await page.route('**/worker.js*', async (route) => {
    const answer = await route.fetch()
    await route.fulfill({ response: answer, body: (await answer.text()).replace('const text = engine.run', "if (data.sql === 'BREAK') throw new Error('a test broke this'); const text = engine.run") })
  })
  await start(page)
  await run(page, 'BREAK')
  await expect(problem(page)).toContainText('That is a mistake in the engine, not in your SQL.')
  await run(page, 'SELECT name FROM cities')
  await expect(rows(page)).toHaveCount(3)
})

test('everything is loaded from under /rowcast/, and nothing from elsewhere', async ({ page }) => {
  const asked: string[] = []
  const missing: string[] = []
  page.on('request', (request) => { if (!/^(data|blob):/.test(request.url())) asked.push(new URL(request.url()).href) })
  page.on('response', (response) => { if (response.status() >= 400) missing.push(response.url()) })
  await page.goto('../rowcast') // Without a slash at the end, as people type it.
  await expect(page.locator('svg.map')).toBeVisible()
  await run(page, 'SELECT name FROM cities')
  await expect(rows(page)).toHaveCount(3)
  expect(asked.filter((each) => !each.startsWith('http://127.0.0.1:4173/rowcast'))).toEqual([])
  expect(missing).toEqual([])
})

test('the preview for LinkedIn and WhatsApp is complete', async ({ page, request }) => {
  await start(page)
  const meta = (name: string) => page.locator(`meta[property="${name}"]`).getAttribute('content')
  expect(await meta('og:title')).toContain('SQL database')
  expect(await meta('og:url')).toBe('https://pranav006svg.github.io/rowcast/')
  expect(await meta('og:image:width')).toBe('1200')
  const image = await meta('og:image') ?? ''
  expect(image).toMatch(/^https:\/\/pranav006svg\.github\.io\/rowcast\/opengraph-image/)
  const file = await request.get(image.replace('https://pranav006svg.github.io', 'http://127.0.0.1:4173'))
  expect(file.headers()['content-type']).toBe('image/png')
  expect((await file.body()).length).toBeLessThan(300_000) // WhatsApp leaves out larger ones.
})
