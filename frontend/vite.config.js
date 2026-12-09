import { defineConfig } from 'vite'

export default defineConfig({
  server: { proxy: {
    '/api/workflows': 'http://127.0.0.1:8081',
    '/api/urls': 'http://127.0.0.1:8080',
  } },
})
