import { defineConfig } from '@playwright/test'

export default defineConfig({
  testDir: './smoke',
  use: {
    baseURL: 'http://127.0.0.1:18080',
    channel: process.env.CAMPUSOS_BROWSER_CHANNEL || undefined,
  },
})
