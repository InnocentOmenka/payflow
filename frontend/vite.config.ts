
import { defineConfig, loadEnv } from 'vite'
import react from '@vitejs/plugin-react'
import tailwindcss from '@tailwindcss/vite'

function validateProductionConfig(env: Record<string, string>) {
  for (const key of ['VITE_KEYCLOAK_URL', 'VITE_KEYCLOAK_REALM', 'VITE_KEYCLOAK_CLIENT_ID']) {
    if (!env[key]?.trim()) throw new Error(`${key} must be configured for a production build.`)
  }

  for (const key of ['VITE_KEYCLOAK_URL', 'VITE_API_BASE_URL']) {
    const value = env[key]?.trim()
    if (!value) continue
    let url: URL
    try {
      url = new URL(value)
    } catch {
      throw new Error(`${key} must be an absolute HTTPS URL in a production build.`)
    }
    if (url.protocol !== 'https:' || ['localhost', '127.0.0.1', '0.0.0.0', '[::1]'].includes(url.hostname)) {
      throw new Error(`${key} must use a public HTTPS URL in a production build.`)
    }
  }
}

export default defineConfig(({ mode }) => {
  const env = loadEnv(mode, process.cwd(), 'VITE_')
  if (mode === 'production') validateProductionConfig(env)
  return {
    plugins: [react(), tailwindcss()],
    server: {
      proxy: {
        '/api': {
          target: env.VITE_DEV_API_PROXY_TARGET || 'http://localhost:18080',
          changeOrigin: true,
        },
      },
    },
  }
})
