import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { test } from 'node:test'

const css = readFileSync(new URL('../../app/tokens.css', import.meta.url), 'utf8')
const [light = '', dark = ''] = css.split('@media (prefers-color-scheme: dark)')
const colors = (text: string) => Object.fromEntries([...text.matchAll(/--([\w-]+): (#[0-9a-f]{6});/g)].map(([, name, value]) => [name, value]))

const light255 = (hex: string, at: number) => {
  const value = parseInt(hex.slice(at, at + 2), 16) / 255
  return value <= 0.04045 ? value / 12.92 : ((value + 0.055) / 1.055) ** 2.4
}
const brightness = (hex: string) => 0.2126 * light255(hex, 1) + 0.7152 * light255(hex, 3) + 0.0722 * light255(hex, 5)
/** As the accessibility rules (WCAG) define it. */
function contrast(a: string, b: string): number {
  const [low = 0, high = 0] = [brightness(a), brightness(b)].sort((x, y) => x - y)
  return (high + 0.05) / (low + 0.05)
}

for (const [name, text] of [['light', light], ['dark', dark]] as const) {
  const all = colors(text)
  for (const ground of ['page', 'band', 'band-next', 'mark']) {
    test(`${name}: text and lines can be read on ${ground}`, () => {
      const on = (color: string) => contrast(all[color] ?? '', all[ground] ?? '')
      for (const ink of ['ink', 'soft']) assert.ok(on(ink) >= 4.5, `${ink} has ${on(ink).toFixed(2)}`)
      if (ground === 'mark') return
      const lines = Object.keys(all).filter((color) => color.startsWith('line-'))
      assert.equal(lines.length, 7)
      const weak = [...lines, 'edge'].filter((line) => on(line) < 3).map((line) => `${line} ${on(line).toFixed(2)}`)
      assert.deepEqual(weak, [])
    })
  }
}
