// What a visitor gets whose browser cannot run WebAssembly. An iPhone in Lockdown Mode is one.
import { expect, test } from '@playwright/test'

test.beforeEach(async ({ page, browserName }) => {
  if (browserName !== 'webkit') return
  await page.addInitScript('delete globalThis.WebAssembly')
  await page.route('**/worker.js*', async (route) => {
    const answer = await route.fetch()
    await route.fulfill({ response: answer, body: `delete globalThis.WebAssembly\n${await answer.text()}` })
  })
})

test('WebAssembly is really off in this browser', async ({ page, browserName }) => {
  test.skip(browserName === 'webkit', 'WebKit has no switch for it, so the tests take it away instead')
  await page.goto('')
  expect(await page.evaluate(() => typeof WebAssembly)).toBe('undefined')
  const inWorker = await page.evaluate(() => new Promise((told) => {
    const worker = new Worker(URL.createObjectURL(new Blob(['postMessage(typeof WebAssembly)'])))
    worker.onmessage = ({ data }) => told(data)
  }))
  expect(inWorker).toBe('undefined')
})

for (const size of [{ width: 1440, height: 900 }, { width: 390, height: 664 }]) {
  test(`recorded runs play, and say that they are recordings, ${size.width} wide`, async ({ page }) => {
    await page.setViewportSize(size)
    await page.goto('')
    await expect(page.getByText('This is a recording.')).toBeVisible()
    await expect(page.getByText('this browser cannot run it')).toBeVisible()
    await expect(page.getByText('Live in your browser')).toHaveCount(0)
    await expect(page.locator('svg.map')).toBeVisible()
    await page.getByRole('button', { name: 'Next' }).click()
    await expect(page.locator('.place')).toHaveText('Stop 2 of 493')
    await page.getByRole('slider').press('End')
    await expect(page.locator('.result tbody tr')).toHaveCount(8)
    // Nobody can type here, so nothing looks as if they could.
    await expect(page.getByLabel('Your SQL')).toHaveCount(0)
    await expect(page.getByRole('button', { name: 'Run', exact: true })).toHaveCount(0)
    await page.getByRole('combobox').first().selectOption('Popular topics')
    await expect(page.getByRole('heading', { name: 'Which topics were borrowed more than 40 times?' })).toBeVisible()
    await page.getByRole('slider').press('End')
    await expect(page.locator('.result')).toContainText('Science')
    await expect(page.getByText('This is a recording.')).toBeVisible()
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
  })
}

test('a recording that does not load says what to do', async ({ page }) => {
  await page.route('**/runs/*.json', (route) => route.abort())
  await page.goto('')
  await expect(page.getByRole('status')).toHaveText('The recording did not load. Check the connection and reload the page.')
})
