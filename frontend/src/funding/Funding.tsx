import { useEffect, useRef, useState } from 'react'
import { initializeFunding, verifyFunding } from '../api/customer'
import type { FundingReceipt, Wallet } from '../api/customer'
import keycloak from '../auth/keycloak'
import { fundingRequest, readFundingAttempt } from '../shared/fundingAttempt'
import type { FundingAttempt as Attempt } from '../shared/fundingAttempt'
import { acquireSubmissionLock, releaseSubmissionLock } from '../shared/submissionLock'
import { transactionStatus } from '../shared/transaction'

const storageKey = () => `payflow.funding.${keycloak.subject ?? 'unknown'}`

function readAttempt(): Attempt | null {
  try { return readFundingAttempt(sessionStorage.getItem(storageKey())) } catch { return null }
}

export default function Funding({ wallets, onSuccess }: { wallets: Wallet[]; onSuccess: () => void }) {
  const [attempt, setAttempt] = useState<Attempt | null>(readAttempt)
  const [receipt, setReceipt] = useState<FundingReceipt | null>(null)
  const [amount, setAmount] = useState('')
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const lock = useRef(false)
  const successNotified = useRef(false)
  const eligible = wallets.filter((wallet) => wallet.currency === 'NGN' && wallet.status === 'ACTIVE')

  function save(value: Attempt) {
    sessionStorage.setItem(storageKey(), JSON.stringify(value))
    setAttempt(value)
  }
  function finish(result: FundingReceipt) {
    setReceipt(result)
    if (result.status === 'SUCCESSFUL' && !successNotified.current) {
      successNotified.current = true
      onSuccess()
    }
  }
  async function check(id: string, signal = new AbortController().signal) {
    if (!acquireSubmissionLock(lock)) return
    setBusy(true)
    setError('')
    try { finish(await verifyFunding(id, signal)) }
    catch (err) { if (!signal.aborted) setError(err instanceof Error ? err.message : 'Could not verify funding.') }
    finally { releaseSubmissionLock(lock); if (!signal.aborted) setBusy(false) }
  }
  // The stored transaction ID, not the provider's redirect parameters, identifies the attempt.
  useEffect(() => {
    if (!attempt?.id) return
    const controller = new AbortController()
    const id = attempt.id
    void Promise.resolve().then(() => { if (!controller.signal.aborted) void check(id, controller.signal) })
    return () => controller.abort()
    // Verify once on mount after returning from checkout; subsequent checks are user initiated.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [])

  async function start(existing?: Attempt) {
    let current = existing
    if (!current) {
      if (!/^(?:0|[1-9]\d{0,11})(?:\.\d{1,2})?$/.test(amount) || Number(amount) < 0.01) {
        setError('Enter an amount from NGN 0.01 up to 999,999,999,999.99, with at most two decimal places.')
        return
      }
      if (!eligible[0]) { setError('An active NGN wallet is required.'); return }
      current = { walletId: eligible[0].id, amount: Number(amount), reference: `fund-${crypto.randomUUID()}`, key: crypto.randomUUID() }
    }
    if (!acquireSubmissionLock(lock)) return
    setBusy(true)
    setError('')
    try {
      // Persist before sending: a lost response must be retried with the same key and body.
      save(current)
      const result = await initializeFunding(fundingRequest(current), current.key, new AbortController().signal)
      save({ ...current, id: result.id })
      finish(result)
      if (result.authorization_url && result.status === 'PENDING' && !result.simulated) {
        const url = new URL(result.authorization_url)
        if (url.protocol !== 'https:' || url.hostname !== 'checkout.paystack.com' || url.username || url.password || url.port) throw new Error('The backend returned an invalid Paystack checkout URL.')
        window.location.assign(url.href)
      }
    } catch (err) { setError(err instanceof Error ? err.message : 'Could not initialize funding.') }
    finally { releaseSubmissionLock(lock); setBusy(false) }
  }
  function reset() {
    sessionStorage.removeItem(storageKey())
    setAttempt(null)
    setReceipt(null)
    setAmount('')
    setError('')
    successNotified.current = false
  }
  const terminal = receipt?.status === 'SUCCESSFUL' || receipt?.status === 'FAILED'
  return <section id="funding" className="rounded-xl border border-slate-200 bg-white p-6 shadow-sm">
    <h2 className="text-lg font-semibold">Fund wallet</h2>
    {!attempt ? <form className="mt-4 space-y-3" onSubmit={(event) => { event.preventDefault(); void start() }}>
      <label className="block text-sm font-medium">Amount (NGN)<input type="text" inputMode="decimal" required value={amount} onChange={(event) => setAmount(event.target.value)} placeholder="0.00" className="mt-1 block w-full rounded-lg border border-slate-300 p-2" /></label>
      {eligible.length === 0 && <p className="text-sm text-slate-600">An active NGN wallet is required to fund your account.</p>}
      <button disabled={busy || eligible.length === 0} className="rounded-lg bg-blue-700 px-4 py-2 text-sm font-medium text-white disabled:opacity-50">{busy ? 'Preparing checkout…' : 'Continue to Paystack'}</button>
    </form> : <div className="mt-4 space-y-3 text-sm">
      <p>Reference: <span className="break-all font-medium">{attempt.reference}</span></p>
      <p role="status">{busy ? 'Checking funding…' : receipt?.status === 'SUCCESSFUL' ? 'Funding successful. Check the wallet balance and recent transactions for the latest data.' : receipt?.status === 'FAILED' ? 'Funding failed.' : receipt ? `Funding status: ${transactionStatus(receipt.status)}. Your wallet has not been credited unless the payment is confirmed.` : 'Funding is awaiting confirmation.'}</p>
      {receipt?.simulated && <p>The backend returned a simulated funding attempt; no Paystack checkout was opened.</p>}
      {!terminal && !attempt.id && <button disabled={busy} onClick={() => void start(attempt)} className="rounded-lg border border-slate-300 px-4 py-2 disabled:opacity-50">Retry the same request</button>}
      {!terminal && attempt.id && <button disabled={busy} onClick={() => void check(attempt.id!)} className="rounded-lg border border-slate-300 px-4 py-2 disabled:opacity-50">Check status</button>}
      {terminal && <button disabled={busy} onClick={reset} className="rounded-lg border border-slate-300 px-4 py-2">Start another funding</button>}
    </div>}
    {error && <p role="alert" className="mt-3 text-sm text-red-700">{error}</p>}
  </section>
}
