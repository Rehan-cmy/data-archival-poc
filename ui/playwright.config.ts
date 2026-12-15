import { defineConfig } from '@playwright/test'

export default defineConfig({
  testDir: 'e2e',
  reporter: 'list',
  // Uses the installed Edge so no browser download is needed (set PW_CHANNEL= to use bundled Chromium).
  use: { baseURL: 'http://127.0.0.1:5175', ...(process.env.PW_CHANNEL === '' ? {} : { channel: process.env.PW_CHANNEL ?? 'msedge' }) },
  webServer: {
    command: 'npm run dev',
    url: 'http://127.0.0.1:5175',
    reuseExistingServer: true,
  },
})
