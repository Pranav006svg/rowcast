import { readFileSync } from 'node:fs'
import AxeBuilder from '@axe-core/playwright'
import { expect, test, type Page } from '@playwright/test'
import type { Example } from '../../lib/run.ts'

const runs = JSON.parse(readFileSync(new URL('../../public/runs/index.json', import.meta.url), 'utf8')) as Example[]
const PHONE = { width: 390, height: 844 }
/** What is left of it between the bars of Safari. */
const SAFARI = { width: 390, height: 664 }

/** Opens a run and fails on anything the browser complains about. */
async function open(page: Page, run = 'science-books-out') {
  const problems: string[] = []
  page.on('pageerror', (error) => problems.push(error.message))
  page.on('console', (message) => { if (message.type() === 'error') problems.push(message.text()) })
  await page.goto(`?run=${run}`)
  await expect(page.locator('svg.map')).toBeVisible()
  return problems
}
/** Every element with its attributes and own text. The order of attributes means nothing. */
const contents = (page: Page) => page.evaluate(() => [...document.querySelectorAll('main *')].map((each) => [
  each.tagName,
  ...[...each.attributes].map((attribute) => `${attribute.name}=${attribute.value}`).sort(),
  ...[...each.childNodes].filter((node) => node.nodeType === Node.TEXT_NODE).map((node) => node.textContent),
].join(' ')))
const scrub = (page: Page) => page.getByRole('slider', { name: 'Place in the run' })
const marked = async (page: Page) => (await page.locator('.sql mark').allTextContents()).join(' + ')
const station = (page: Page, name: string) => page.locator('.station', { hasText: name })

for (const run of runs) {
  test(`${run.id}: starts, ends and shows the result of the engine`, async ({ page }) => {
    const problems = await open(page, run.id)
    await expect(page.getByRole('heading', { name: run.question })).toBeVisible()
    await expect(page.getByLabel('Your SQL')).toHaveValue(run.sql)
    await expect(page.locator('pre.sql')).toHaveText(run.sql)
    await scrub(page).press('End')
    const file = JSON.parse(readFileSync(new URL(`../../public/runs/${run.id}.json`, import.meta.url), 'utf8')) as { rows: string[][]; total: number; events: unknown[] }
    await expect(page.locator('.result tbody tr')).toHaveCount(file.rows.length)
    await expect(page.locator('.result tbody tr').first()).toContainText((file.rows[0]?.[0] ?? '').replaceAll("'", ''))
    await expect(page.getByText('Cut short:')).toHaveCount(file.total > file.events.length ? 1 : 0)
    // The engine makes no forecast before Day 12, so the page must not show one.
    await expect(page.locator('body')).not.toContainText(/forecast/i)
    await expect(page.locator('body')).not.toContainText(/undefined|NaN|\[object/)
    expect(problems).toEqual([])
  })
}

test('a run that was cut says how much is missing', async ({ page }) => {
  await open(page, 'never-borrowed')
  await expect(page.locator('.groups')).toContainText('this run had 98,247 events, and only the first 12,000 were kept')
  await scrub(page).press('End')
  await expect(page.getByRole('heading', { name: 'The recording ends here' })).toBeVisible()
})

test('back, next and the keys move one stop, and nothing moves by itself', async ({ page }) => {
  await open(page)
  const place = page.locator('.place')
  await expect(place).toHaveText('Stop 1 of 493')
  await page.waitForTimeout(600)
  await expect(place).toHaveText('Stop 1 of 493')
  await expect(page.getByRole('button', { name: 'Back' })).toBeDisabled()
  await page.getByRole('button', { name: 'Next' }).click()
  await expect(place).toHaveText('Stop 2 of 493')
  await page.keyboard.press('ArrowRight')
  await expect(place).toHaveText('Stop 3 of 493')
  await page.keyboard.press('ArrowLeft')
  await page.getByRole('button', { name: 'Back' }).click()
  await expect(place).toHaveText('Stop 1 of 493')
})

test('going back shows exactly what was there before', async ({ page }) => {
  await open(page)
  await scrub(page).fill('90')
  await expect(page.locator('.place')).toHaveText('Stop 91 of 493')
  const before = await contents(page)
  await page.keyboard.press('ArrowRight')
  await expect(page.locator('.place')).toHaveText('Stop 92 of 493')
  await page.keyboard.press('ArrowLeft')
  await expect(page.locator('.place')).toHaveText('Stop 91 of 493')
  expect(await contents(page)).toEqual(before)
})

test('play runs, pauses, and stops at the end', async ({ page }) => {
  await open(page)
  await page.getByLabel('Speed').selectOption('Fast')
  await page.locator('h1').click()
  await page.keyboard.press('Space')
  await expect(page.getByRole('button', { name: 'Pause' })).toBeVisible()
  await expect(page.locator('.place')).not.toHaveText('Stop 1 of 493')
  await page.keyboard.press('Space')
  await expect(page.getByRole('button', { name: 'Play' })).toBeVisible()
  const at = await page.locator('.place').textContent()
  await page.waitForTimeout(300)
  await expect(page.locator('.place')).toHaveText(at ?? '')
  await scrub(page).fill('485')
  await page.getByRole('button', { name: 'Play' }).click()
  await expect(page.locator('.place')).toHaveText('Stop 493 of 493')
  await expect(page.getByRole('button', { name: 'Play' })).toBeVisible()
})

test('a step marks the part of the SQL that the engine named', async ({ page }) => {
  await open(page)
  await station(page, 'Join books').click()
  expect(await marked(page)).toBe('JOIN books b ON b.code = l.book')
  await expect(page.locator('.chosen')).toContainText('The engine’s plan says: join with a hash table on b.code = l.book.')
  await station(page, 'Filter').focus()
  await page.keyboard.press('Enter')
  expect(await marked(page)).toBe("l.returned IS NULL + b.topic = 'Science'")
  await page.keyboard.press('Escape')
  await expect(page.locator('.chosen')).toHaveCount(0)
})

test('the map, the SQL, the memory and the file show the same moment', async ({ page }) => {
  await open(page, 'one-member')
  await page.getByLabel('One stop is').selectOption('every event')
  const now = page.locator('.now')
  while (!(await now.textContent())?.startsWith('Page 23 was read from the file')) await page.keyboard.press('ArrowRight')
  await expect(page.locator('.pool li[data-new]')).toContainText('23')
  await expect(page.locator('.file [data-last]')).toContainText('23')
  await expect(page.locator('.station[data-now]')).toContainText('Look up members')
  expect(await marked(page)).toBe('members + id = 788')
  await page.keyboard.press('ArrowRight')
  await expect(now).toHaveText('The search reached page 23 of the index, a leaf.')
  await expect(page.locator('.tree .on')).toHaveText('640–852')
})

test('changing the size of a stop stays at the same event', async ({ page }) => {
  await open(page)
  await scrub(page).fill('200')
  const sentence = await page.locator('.station').allTextContents()
  await page.getByLabel('One stop is').selectOption('every event')
  await expect(page.locator('.groups')).toContainText('This run had 8,845 events. Each is a stop.')
  expect(await page.locator('.station').allTextContents()).toEqual(sentence)
})

test('the keys work from the moment the map is there', async ({ page }) => {
  // Presses the key in the same instant that the map enters the page, which no visitor can beat.
  await page.addInitScript(() => {
    const watch = new MutationObserver(() => {
      if (!document.querySelector('svg.map')) return
      watch.disconnect()
      dispatchEvent(new KeyboardEvent('keydown', { key: 'ArrowRight' }))
    })
    watch.observe(document, { childList: true, subtree: true })
  })
  await open(page)
  await expect(page.getByRole('button', { name: 'Back' })).toBeEnabled()
})

test('everything can be reached with the keyboard, and the focus can be seen', async ({ page, browserName }) => {
  test.skip(browserName === 'webkit', 'Safari on a Mac skips buttons unless the user turns that on')
  await open(page)
  await page.keyboard.press('ArrowRight') // So that Back can be used too.
  const reached: string[] = []
  for (let i = 0; i < 32; i++) {
    await page.keyboard.press('Tab')
    reached.push(await page.evaluate(() => {
      const at = document.activeElement
      return at && at !== document.body ? (at.getAttribute('aria-label') ?? at.closest('label')?.querySelector('span')?.textContent ?? at.textContent ?? '') : ''
    }))
  }
  for (const name of ['Read loans', 'Look up members', 'Join books', 'Limit', 'One stop is', 'Back', 'Play', 'Next', 'Place in the run', 'Speed', 'Code on GitHub', 'Example', 'Your SQL', 'Run', 'Reset', 'Join with', 'Tables you can use']) {
    expect(reached.some((each) => each.startsWith(name)), `${name} in ${reached.join(' | ')}`).toBe(true)
  }
  await station(page, 'Join books').focus()
  await page.keyboard.press('Shift+Tab')
  const ring = await page.evaluate(() => getComputedStyle(document.querySelector('.station:focus-visible .frame') as Element).strokeWidth)
  expect(ring).toBe('2.5px')
})

for (const scheme of ['light', 'dark'] as const) {
  for (const size of [{ width: 1440, height: 900 }, PHONE]) {
    test(`no accessibility faults, ${scheme}, ${size.width} wide`, async ({ page }) => {
      await page.setViewportSize(size)
      await page.emulateMedia({ colorScheme: scheme, reducedMotion: 'reduce' })
      for (const run of ['science-books-out', 'who-borrowed-cosmos']) {
        await open(page, run)
        await scrub(page).fill('60')
        await station(page, 'Filter').focus()
        await page.keyboard.press('Enter')
        const { violations } = await new AxeBuilder({ page }).analyze()
        expect(violations.map((each) => `${each.id}: ${each.nodes.map((node) => node.html.slice(0, 120)).join(' ; ')}`)).toEqual([])
      }
    })
  }
}

test('no movement for people who ask for less', async ({ page }) => {
  await page.emulateMedia({ reducedMotion: 'reduce' })
  await open(page)
  const times = await page.evaluate(() => [...document.querySelectorAll('*')].map((each) => getComputedStyle(each).transitionDuration))
  expect(times.every((time) => time.split(', ').every((each) => each === '0s'))).toBe(true)
  expect(await page.evaluate(() => document.getAnimations().length)).toBe(0)
})

for (const width of [1440, 1024, 768, 390, 320]) {
  test(`nothing is cut off at ${width} px`, async ({ page }) => {
    await page.setViewportSize({ width, height: width < 700 ? 700 : 900 })
    for (const run of runs) {
      await open(page, run.id)
      await scrub(page).press('End')
      if (width < 700) await page.getByRole('button', { name: 'Write SQL' }).click()
      const wrong = await page.evaluate(() => {
        const wrong: string[] = []
        if (document.documentElement.scrollWidth > innerWidth) wrong.push(`the page is ${document.documentElement.scrollWidth} px wide`)
        const controls = [...document.querySelectorAll<HTMLElement>('button, select, .player input, .place, header a')].filter((each) => each.offsetParent ?? each.closest('.player'))
        const boxes = controls.map((each) => each.getBoundingClientRect()).filter((box) => box.width > 0)
        boxes.forEach((box, i) => {
          if (box.left < 0 || box.right > innerWidth) wrong.push(`${controls[i]?.textContent} sticks out`)
        })
        const player = [...document.querySelectorAll<HTMLElement>('.player button, .player select, .player input, .place')]
        player.forEach((a, i) => player.slice(i + 1).forEach((b) => {
          const [p, q] = [a.getBoundingClientRect(), b.getBoundingClientRect()]
          if (p.left < q.right - 1 && q.left < p.right - 1 && p.top < q.bottom - 1 && q.top < p.bottom - 1) wrong.push(`${a.textContent || 'slider'} covers ${b.textContent}`)
        }))
        for (const cell of document.querySelectorAll('.pool li span')) {
          // One line for each word. More lines mean that a word was broken.
          const lines = cell.getBoundingClientRect().height / parseFloat(getComputedStyle(cell).lineHeight)
          if (lines > (cell.textContent ?? '').split(' ').length + 0.5) wrong.push(`${cell.textContent} is broken`)
        }
        // The chosen words of a list must fit into it, next to its arrow.
        const pen = document.createElement('canvas').getContext('2d') as CanvasRenderingContext2D
        for (const select of document.querySelectorAll('select')) {
          if (!select.offsetParent && !select.closest('.player')) continue // The SQL is closed on a phone.
          const style = getComputedStyle(select)
          pen.font = `${style.fontWeight} ${style.fontSize} ${style.fontFamily}`
          const words = Math.max(...[...select.options].map((option) => pen.measureText(option.text).width))
          const room = select.clientWidth - parseFloat(style.paddingLeft) - parseFloat(style.paddingRight) - 16
          if (words > room) wrong.push(`a list cuts its words: ${Math.round(words)} in ${Math.round(room)} px`)
        }
        return wrong
      })
      expect(wrong, run.id).toEqual([])
    }
  })
}

test('on a phone the map comes soon, the SQL opens, and the player stays in reach', async ({ page }) => {
  await page.setViewportSize(SAFARI)
  await open(page)
  const map = await page.locator('svg.map').boundingBox()
  expect(map?.y).toBeLessThan(SAFARI.height * 0.5)
  await expect(page.getByLabel('Your SQL')).toBeHidden()
  const button = page.getByRole('button', { name: 'Write SQL' })
  await expect(button).toHaveAttribute('aria-expanded', 'false')
  await button.click()
  await expect(page.getByLabel('Your SQL')).toBeVisible()
  await page.getByRole('button', { name: 'Hide the SQL' }).click()
  for (const y of [0, 600, 5000]) {
    await page.evaluate((y) => scrollTo(0, y), y)
    await expect(page.getByRole('button', { name: 'Play' })).toBeInViewport({ ratio: 1 })
  }
  // A step shows its words from the SQL right above the player, though the SQL is closed.
  await station(page, 'Join books').click()
  await expect(page.locator('.chosen code')).toHaveText('JOIN books b ON b.code = l.book')
  await expect(page.locator('.chosen')).toBeInViewport({ ratio: 1 })
  const panel = await page.locator('.chosen').boundingBox()
  const player = await page.locator('.player').boundingBox()
  expect(Math.abs((panel?.y ?? 0) + (panel?.height ?? 0) - (player?.y ?? 0))).toBeLessThan(2)
})

test('on a laptop the map and the memory are on the screen together, also with a step chosen', async ({ page }) => {
  await open(page)
  const inSight = async () => {
    const pool = await page.locator('.pool').boundingBox()
    const player = await page.locator('.player').boundingBox()
    expect((pool?.y ?? 0) + 110).toBeLessThan(player?.y ?? 0)
  }
  await inSight()
  await station(page, 'Join members').click()
  await inSight()
})

test('the name of a table in memory is never broken in two', async ({ page }) => {
  for (const width of [1920, 1440, 1280, 1180, 1024, 768, 390]) {
    await page.setViewportSize({ width, height: 800 })
    await open(page)
    const broken = await page.evaluate(() => [...document.querySelectorAll('.pool li')].flatMap((box) => {
      const words = document.createTreeWalker(box, NodeFilter.SHOW_TEXT)
      const wrong: string[] = []
      for (let text = words.nextNode(); text; text = words.nextNode()) {
        for (const { 0: word, index } of (text.textContent ?? '').matchAll(/\S+/g)) {
          const range = document.createRange()
          range.setStart(text, index)
          range.setEnd(text, index + word.length)
          if (new Set([...range.getClientRects()].map((each) => Math.round(each.top))).size > 1) wrong.push(word)
        }
      }
      return wrong
    }))
    expect(broken, `${width} px`).toEqual([])
  }
})
