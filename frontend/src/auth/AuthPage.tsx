import { useContext, useState } from 'react'
import { AuthContext } from './AuthContext'

export default function AuthPage() {
  const auth = useContext(AuthContext)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  if (!auth) throw new Error('AuthPage must be used inside AuthProvider')

  async function continueToAccount(action: () => Promise<void>) {
    if (busy) return
    setBusy(true)
    setError('')
    try { await action() } catch { setError('We couldn’t open your account securely. Please try again.') }
    finally { setBusy(false) }
  }

  return <main className="flex min-h-screen items-center justify-center bg-slate-50 px-5 py-10 text-slate-900">
    <div className="w-full max-w-md">
      <p className="mb-8 text-center text-3xl font-bold tracking-tight text-blue-700">PayFlow</p>
      <section aria-labelledby="welcome-title" className="rounded-2xl border border-slate-200 bg-white p-6 shadow-sm sm:p-9">
        <p className="text-sm font-semibold text-blue-700">Your money, made simpler</p>
        <h1 id="welcome-title" className="mt-3 text-3xl font-semibold tracking-tight">Welcome to PayFlow</h1>
        <p className="mt-3 leading-6 text-slate-600">Manage your wallet, send money and keep track of your payments in one place.</p>
        {auth.sessionExpired && <p role="status" className="mt-5 rounded-lg bg-amber-50 p-3 text-sm text-amber-900">Your session has ended. Sign in again to continue.</p>}
        {error && <p role="alert" className="mt-5 text-sm text-red-700">{error}</p>}
        <div className="mt-7 grid gap-3"><button disabled={busy} onClick={() => void continueToAccount(auth.login)} className="rounded-lg bg-blue-700 px-5 py-3 font-semibold text-white hover:bg-blue-800 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-blue-700 disabled:opacity-50">{busy ? 'Please wait…' : 'Sign in'}</button><button disabled={busy} onClick={() => void continueToAccount(auth.register)} className="rounded-lg border border-slate-300 px-5 py-3 font-semibold hover:bg-slate-50 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-blue-700 disabled:opacity-50">Create account</button></div>
        <p className="mt-6 text-center text-sm text-slate-600">Forgot your password? <button disabled={busy} onClick={() => void continueToAccount(auth.login)} className="font-semibold text-blue-700 underline disabled:opacity-50">Open secure sign-in for recovery</button></p>
        <p className="mt-2 text-center text-xs text-slate-500">If enabled by your account administrator, choose “Forgot password?” on the Keycloak sign-in screen.</p>
      </section>
    </div>
  </main>
}
