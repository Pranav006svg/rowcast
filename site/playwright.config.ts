import { defineConfig } from '@playwright/test'

// Tests the built site, not the development server, so that what is tested is what gets published.
const OFF = '**/no-wasm.spec.ts'

export default defineConfig({
  testDir: 'test/browser',
  fullyParallel: true,
  workers: 4,
  forbidOnly: Boolean(process.env.CI),
  reporter: 'list',
  use: { baseURL: 'http://127.0.0.1:4173/rowcast/', viewport: { width: 1440, height: 900 } },
  webServer: { command: 'node test/serve.ts', url: 'http://127.0.0.1:4173/rowcast/', reuseExistingServer: false },
  projects: [
    { name: 'chromium', use: { browserName: 'chromium' }, testIgnore: OFF },
    { name: 'firefox', use: { browserName: 'firefox' }, testIgnore: OFF },
    { name: 'webkit', use: { browserName: 'webkit' }, testIgnore: OFF },
    // The same browsers with WebAssembly turned off, in the page and in its workers. WebKit has no
    // switch for it, so there the tests take it away.
    { name: 'chromium-off', testMatch: OFF, use: { browserName: 'chromium', launchOptions: { args: ['--js-flags=--jitless'] } } },
    { name: 'firefox-off', testMatch: OFF, use: { browserName: 'firefox', launchOptions: { firefoxUserPrefs: { 'javascript.options.wasm': false } } } },
    { name: 'webkit-off', testMatch: OFF, use: { browserName: 'webkit' } },
  ],
})
