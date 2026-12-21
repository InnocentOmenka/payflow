import { useRef, useState } from 'react'
import { ApiError, getMerchantPayment, resolveMerchant, sendMerchantPayment } from '../api/customer'
import type { Merchant, Wallet } from '../api/customer'
import { movementRequest, readMovementAttempt } from '../shared/movementAttempt'
import type { MovementAttempt as Attempt } from '../shared/movementAttempt'
import { createMerchantAttempt, isValidMerchantCode, merchantMatchesCode } from '../shared/merchant'
import { isCurrentRecipientLookup } from '../shared/recipient'
import { acquireSubmissionLock, releaseSubmissionLock } from '../shared/submissionLock'
import keycloak from '../auth/keycloak'
import { transactionStatus } from '../shared/transaction'

const storageKey = () => `payflow.merchant-payment.${keycloak.subject ?? 'unknown'}`

function readAttempt(): Attempt | null {
  try { return readMovementAttempt(sessionStorage.getItem(storageKey())) } catch { return null }
}

export default function MerchantPayment({ wallets, onSuccess }: { wallets: Wallet[]; onSuccess: () => void }) {
  const [attempt, setAttempt] = useState<Attempt | null>(readAttempt)
  const [draft, setDraft] = useState<Attempt | null>(null)
  const [code, setCode] = useState('')
  const [merchant, setMerchant] = useState<Merchant | null>(null)
  const [amount, setAmount] = useState('')
  const [busy, setBusy] = useState(false)
  const [lookupBusy, setLookupBusy] = useState(false)
  const [error, setError] = useState('')
  const lock = useRef(false)
  const lookupSequence = useRef(0)
  const lookupController = useRef<AbortController | null>(null)
  const sourceWallet = wallets.find((wallet) => wallet.currency === 'NGN' && wallet.status === 'ACTIVE')
  const verified = merchantMatchesCode(merchant, code, sourceWallet?.id ?? '')

  function save(next: Attempt) {
    sessionStorage.setItem(storageKey(), JSON.stringify(next))
    setAttempt(next)
  }
  function changeCode(value: string) {
    lookupSequence.current += 1
    lookupController.current?.abort()
    lookupController.current = null
    setLookupBusy(false)
    setMerchant(null)
    setDraft(null)
    setError('')
    setCode(value)
  }
  async function lookup() {
    if (!isValidMerchantCode(code)) { setError('Enter a merchant code of 3–32 letters, numbers or hyphens.'); return }
    lookupController.current?.abort()
    const controller = new AbortController()
    lookupController.current = controller
    const sequence = ++lookupSequence.current
    setMerchant(null)
    setLookupBusy(true)
    setError('')
    try {
      const result = await resolveMerchant(code.trim(), controller.signal)
      if (controller.signal.aborted || !isCurrentRecipientLookup(sequence, lookupSequence.current)) return
      if (!merchantMatchesCode(result, code, sourceWallet?.id ?? '')) { setError('The merchant could not be verified. Check the code and try again.'); return }
      setMerchant(result)
    } catch (err) {
      if (controller.signal.aborted || !isCurrentRecipientLookup(sequence, lookupSequence.current)) return
      setError(err instanceof ApiError && err.status === 404 ? 'No active merchant uses this code.' : err instanceof Error ? err.message : 'Could not look up this merchant.')
    } finally {
      if (isCurrentRecipientLookup(sequence, lookupSequence.current)) { setLookupBusy(false); lookupController.current = null }
    }
  }
  function prepare(event: React.FormEvent<HTMLFormElement>) {
    event.preventDefault()
    if (!sourceWallet) { setError('An active NGN wallet is required.'); return }
    const next = createMerchantAttempt(merchant, code, sourceWallet.id, amount, `merchant-${crypto.randomUUID()}`, crypto.randomUUID())
    if (!next) {
      setError(verified ? 'Enter an amount from NGN 0.01 to 999,999,999,999.99 with at most two decimal places.' : 'Look up and verify the merchant before reviewing the payment.')
      return
    }
    setError('')
    setDraft(next)
  }
  async function submit(current: Attempt, first: boolean) {
    if (first && (!verified || current.destinationWallet !== merchant?.destination_wallet || current.amount !== Number(amount))) {
      setError('The merchant details changed. Look up the merchant again before confirming.')
      setDraft(null)
      return
    }
    if (!acquireSubmissionLock(lock)) return
    setBusy(true)
    setError('')
    try { save(current) } catch {
      setError('Unable to save this attempt in the browser. The payment was not sent; enable session storage and try again.')
      releaseSubmissionLock(lock)
      setBusy(false)
      return
    }
    setDraft(null)
    try {
      // The exact request was saved before sending, so a lost response can be retried safely.
      const receipt = await sendMerchantPayment(movementRequest(current), current.key, new AbortController().signal)
      save({ ...current, receipt })
      if (receipt.status === 'SUCCESSFUL') onSuccess()
    } catch (err) {
      if (first && err instanceof ApiError && err.status === 409 && err.code === 'INSUFFICIENT_FUNDS') {
        try { save({ ...current, rejected: err.message }) } catch { setError('Could not save the payment result. Keep this page open and check your transaction history.') }
      } else setError(`${err instanceof Error ? err.message : 'The request failed.'} The payment result is uncertain; retry the same request or check its reference before starting another payment.`)
    } finally { releaseSubmissionLock(lock); setBusy(false) }
  }
  async function check(current: Attempt) {
    if (!current.receipt || !acquireSubmissionLock(lock)) return
    setBusy(true)
    setError('')
    try {
      const receipt = await getMerchantPayment(current.receipt.id, new AbortController().signal)
      save({ ...current, receipt })
      if (receipt.status === 'SUCCESSFUL' && current.receipt.status !== 'SUCCESSFUL') onSuccess()
    } catch (err) { setError(err instanceof Error ? err.message : 'Could not check payment status.') }
    finally { releaseSubmissionLock(lock); setBusy(false) }
  }
  function reset() {
    sessionStorage.removeItem(storageKey())
    setAttempt(null)
    setDraft(null)
    setCode('')
    setMerchant(null)
    setAmount('')
    setError('')
  }
  const status = attempt?.receipt?.status
  const terminal = status === 'SUCCESSFUL' || status === 'FAILED' || Boolean(attempt?.rejected)
  const button = 'rounded-lg border border-slate-300 px-4 py-2 text-sm font-medium disabled:opacity-50'
  return <section id="merchant-payment" className="rounded-xl border border-slate-200 bg-white p-6 shadow-sm">
    <h2 className="text-lg font-semibold">Pay merchant</h2>
    {!attempt && !draft && <form onSubmit={prepare} className="mt-4 space-y-3">
      <label className="block text-sm font-medium">Merchant code<input value={code} onChange={(event) => changeCode(event.target.value)} required maxLength={32} autoComplete="off" aria-describedby="merchant-help" className="mt-1 block w-full rounded-lg border border-slate-300 p-2 uppercase" /></label>
      <p id="merchant-help" className="text-sm text-slate-600">Enter the code shown by the merchant. PayFlow confirms the merchant’s registered name before you pay.</p>
      <button type="button" disabled={lookupBusy || !sourceWallet} onClick={() => void lookup()} className={button}>{lookupBusy ? 'Looking up merchant…' : 'Find merchant'}</button>
      {verified && <p role="status" className="rounded-lg bg-blue-50 p-3 text-sm text-blue-900">Merchant verified: <strong>{merchant.display_name}</strong> ({merchant.code})</p>}
      <label className="block text-sm font-medium">Amount (NGN)<input value={amount} onChange={(event) => setAmount(event.target.value)} type="text" inputMode="decimal" required placeholder="0.00" className="mt-1 block w-full rounded-lg border border-slate-300 p-2" /></label>
      {!sourceWallet && <p className="text-sm text-slate-600">An active NGN wallet is required to pay a merchant.</p>}
      <button disabled={!sourceWallet || !verified} className="rounded-lg bg-blue-700 px-4 py-2 text-sm font-medium text-white disabled:opacity-50">Review payment</button>
    </form>}
    {draft && !attempt && <div className="mt-4 space-y-3 text-sm"><h3 className="font-semibold">Confirm payment</h3><p>Merchant: <strong>{merchant?.display_name}</strong> ({merchant?.code})</p><p>Amount: <strong>NGN {draft.amount.toFixed(2)}</strong></p><p>PayFlow verified this merchant. Confirm the merchant and amount before paying.</p><div className="flex flex-wrap gap-2"><button disabled={busy || !verified} onClick={() => void submit(draft, true)} className="rounded-lg bg-blue-700 px-4 py-2 font-medium text-white disabled:opacity-50">{busy ? 'Sending…' : 'Confirm and pay'}</button><button disabled={busy} onClick={() => setDraft(null)} className={button}>Edit</button></div></div>}
    {attempt && <div className="mt-4 space-y-3 text-sm"><p>Amount: <strong>NGN {attempt.amount.toFixed(2)}</strong></p><p>Reference: <span className="break-all">{attempt.reference}</span></p><p role="status">{busy ? 'Checking payment…' : attempt.rejected ? attempt.rejected : status === 'SUCCESSFUL' ? 'Payment successful.' : status === 'FAILED' ? 'Payment failed.' : status ? `Payment status: ${transactionStatus(status)}.` : 'Payment result is uncertain. Retry the same request to resolve it.'}</p>
      {!terminal && !attempt.receipt && <button disabled={busy} onClick={() => void submit(attempt, false)} className={button}>Retry same payment</button>}
      {!terminal && attempt.receipt && <button disabled={busy} onClick={() => void check(attempt)} className={button}>Check status</button>}
      {terminal && <button disabled={busy} onClick={reset} className={button}>Start another payment</button>}
    </div>}
    {error && <p role="alert" className="mt-3 text-sm text-red-700">{error}</p>}
  </section>
}
