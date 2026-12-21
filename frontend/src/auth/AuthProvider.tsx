import { useEffect, useState } from 'react'
import { AuthContext } from './AuthContext'
import type { ReactNode } from 'react'
import keycloak from './keycloak'

export function AuthProvider({ children }: { children: ReactNode }) {
  const [authenticated, setAuthenticated] = useState(false)
  const [initialized, setInitialized] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const [sessionExpired, setSessionExpired] = useState(false)

  useEffect(() => {
    let active = true
    keycloak.onAuthLogout = () => { if (active) { setAuthenticated(false); setSessionExpired(true) } }

    keycloak
      .init({
        onLoad: 'check-sso',
        pkceMethod: 'S256',
        checkLoginIframe: false,
      })
      .then((isAuthenticated) => {
        if (!active) return
        setAuthenticated(isAuthenticated)
        setInitialized(true)
      })
      .catch((err: unknown) => {
        console.error('Keycloak initialization failed', err)
        if (!active) return
        setError('We couldn’t connect to your account. Please refresh the page and try again.')
        setInitialized(true)
      })

    return () => {
      active = false
      keycloak.onAuthLogout = undefined
    }
  }, [])

  const login = async () => {
    await keycloak.login({ redirectUri: window.location.origin + window.location.pathname })
  }

  const register = async () => {
    await keycloak.register({ redirectUri: window.location.origin + '/' })
  }

  const logout = async () => {
    await keycloak.logout({ redirectUri: window.location.origin + '/' })
  }

  if (!initialized) {
    return <main className="flex min-h-screen items-center justify-center bg-slate-50 p-6 text-slate-600"><p role="status">Preparing your account…</p></main>
  }

  if (error) {
    return <main className="flex min-h-screen items-center justify-center bg-slate-50 p-6"><div className="w-full max-w-md rounded-2xl border border-slate-200 bg-white p-8"><p className="mb-4 text-xl font-bold text-blue-700">PayFlow</p><p role="alert" className="text-slate-700">{error}</p><button onClick={() => window.location.reload()} className="mt-5 rounded-lg bg-blue-700 px-4 py-2 text-white">Try again</button></div></main>
  }

  return (
    <AuthContext.Provider
      value={{ authenticated, initialized, sessionExpired, login, register, logout }}
    >
      {children}
    </AuthContext.Provider>
  )
}
