import { defineConfig } from 'vite'

export default defineConfig({
  server: { host: '127.0.0.1', proxy: {
    '/api': 'http://127.0.0.1:18081',
    ...(process.env.CAMPUSOS_DEV_IDENTITY_ORIGIN ? { '/auth': process.env.CAMPUSOS_DEV_IDENTITY_ORIGIN } : {}),
  } },
})
