import { useRef, useState } from 'react'
import { ApiError, resolveBankAccount } from '../api/customer'
import type { BankAccount } from '../api/customer'
import { banks, isNuban } from '../shared/banks'

/** Bank name enquiry: shows who owns an account at another bank before any money moves. */
export default function BankLookup() {
  const [bank, setBank] = useState('')
  const [account, setAccount] = useState('')
  const [result, setResult] = useState<BankAccount | null>(null)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const controller = useRef<AbortController | null>(null)

  function change(update: () => void) {
    controller.current?.abort()
    setResult(null)
    setError('')
    update()
  }
  async function lookup(event: React.FormEvent<HTMLFormElement>) {
    event.preventDefault()
    if (!bank || !isNuban(account)) { setError('Choose a bank and enter its 10-digit account number.'); return }
    controller.current?.abort()
    const current = new AbortController()
    controller.current = current
    setBusy(true)
    setError('')
    try {
      const found = await resolveBankAccount(account.trim(), bank, current.signal)
      if (!current.signal.aborted) setResult(found)
    } catch (err) {
      if (current.signal.aborted) return
      if (err instanceof ApiError && err.code === 'LOOKUP_LIMIT_REACHED') setError('Daily bank lookup limit reached. Please try again tomorrow.')
      else if (err instanceof ApiError && err.status === 404) setError('No account found. Check the bank and account number.')
      else setError(err instanceof Error ? err.message : 'Could not look up this account.')
    } finally {
      if (!current.signal.aborted) setBusy(false)
    }
  }
  const bankName = banks.find((item) => item.code === result?.bank_code)?.name
  return <section id="bank-lookup" className="rounded-xl border border-slate-200 bg-white p-6 shadow-sm">
    <h2 className="text-lg font-semibold">Check a bank account</h2>
    <form onSubmit={(event) => void lookup(event)} className="mt-4 space-y-3">
      <label className="block text-sm font-medium">Bank<select value={bank} onChange={(event) => change(() => setBank(event.target.value))} required className="mt-1 block w-full rounded-lg border border-slate-300 p-2"><option value="">Choose a bank</option>{banks.map((item) => <option key={item.code} value={item.code}>{item.name}</option>)}</select></label>
      <label className="block text-sm font-medium">Account number<input value={account} onChange={(event) => change(() => setAccount(event.target.value))} required inputMode="numeric" maxLength={10} autoComplete="off" className="mt-1 block w-full rounded-lg border border-slate-300 p-2" /></label>
      <button disabled={busy} className="rounded-lg border border-slate-300 px-4 py-2 text-sm font-medium disabled:opacity-50">{busy ? 'Checking…' : 'Check name'}</button>
    </form>
    {result && <p role="status" className="mt-3 rounded-lg bg-blue-50 p-3 text-sm text-blue-900">Account name: <strong>{result.account_name}</strong> ({bankName ?? result.bank_code}, {result.account_number}){result.simulated && <span className="block text-xs text-blue-800">Simulated lookup: local test mode, not a real bank record.</span>}</p>}
    {error && <p role="alert" className="mt-3 text-sm text-red-700">{error}</p>}
  </section>
}
